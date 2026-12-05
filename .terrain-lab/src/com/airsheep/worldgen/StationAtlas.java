package com.airsheep.worldgen;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.Set;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.storage.LevelResource;

/** Enumerates placed or planned villages without adding chunk tickets. */
final class StationAtlas {
    static final ResourceLocation VILLAGE = ResourceLocation.fromNamespaceAndPath("island_test", "station_village");
    private static final int EDGE_MARGIN = 128;
    private static final int SCAN_BATCH = 64;
    private static final int MAX_CACHED_CANDIDATES = 65000;
    private static final ForkJoinPool PLANNER = new ForkJoinPool(Math.clamp(
        Runtime.getRuntime().availableProcessors() / 2, 1, 6));
    private static final Map<ServerLevel, Map<Long, Optional<BlockPos>>> PREDICTIONS = new WeakHashMap<>();
    private static final Set<StructureTemplateManager> WARM_TEMPLATES = Collections.newSetFromMap(new WeakHashMap<>());
    private static final FieldSelector STATUS = new FieldSelector(StringTag.TYPE, "Status");
    private static final FieldSelector START = new FieldSelector(List.of("structures", "starts"), CompoundTag.TYPE, VILLAGE.toString());

    private StationAtlas() {}

    static List<IslandChart.Node> stations(ServerLevel level, Map<Long, BlockPos> indexed, int x, int z, int width)
        throws IOException {
        int radius = width / 2;
        int west = (x - radius - EDGE_MARGIN) >> 4;
        int east = (x + radius + EDGE_MARGIN) >> 4;
        int north = (z - radius - EDGE_MARGIN) >> 4;
        int south = (z + radius + EDGE_MARGIN) >> 4;
        var registry = level.registryAccess();
        var structure = registry.registryOrThrow(Registries.STRUCTURE)
            .getHolderOrThrow(ResourceKey.create(Registries.STRUCTURE, VILLAGE));
        var chunks = level.getChunkSource();
        var settings = chunks.getGeneratorState();
        Map<Long, IslandChart.Node> stations = new LinkedHashMap<>();
        indexed.forEach((chunk, pos) -> put(stations, chunk, pos, IslandChart.Kind.STATION, x, z, radius));
        if (!level.structureManager().shouldGenerateStructures()) {
            return List.copyOf(stations.values());
        }

        var generator = chunks.getGenerator();
        var randomState = chunks.randomState();
        var village = structure.value();
        var candidates = new ArrayList<ChunkPos>();
        for (var placement : settings.getPlacementsForStructure(structure)) {
            if (!(placement instanceof RandomSpreadStructurePlacement spread)) {
                continue;
            }
            int spacing = spread.spacing();
            for (int cz = Math.floorDiv(north, spacing) * spacing; cz <= south; cz += spacing) {
                for (int cx = Math.floorDiv(west, spacing) * spacing; cx <= east; cx += spacing) {
                    ChunkPos chunk = spread.getPotentialStructureChunk(settings.getLevelSeed(), cx, cz);
                    if (chunk.x >= west && chunk.x <= east && chunk.z >= north && chunk.z <= south
                        && !indexed.containsKey(chunk.toLong()) && placement.isStructureChunk(settings, chunk.x, chunk.z)) {
                        candidates.add(chunk);
                    }
                }
            }
        }

        // The seed bounds the search. Visit saved metadata only at potential starts;
        // already observed villages, including legacy off-grid starts, come from the index.
        var saved = readSavedCandidates(level, candidates);
        var context = StructurePieceSerializationContext.fromLevel(level);
        for (var entry : saved.entrySet()) {
            CompoundTag startTag = entry.getValue().getCompound("structures").getCompound("starts").getCompound(VILLAGE.toString());
            if (!startTag.isEmpty() && !startTag.getString("id").equals("INVALID")) {
                StructureStart start = StructureStart.loadStaticStart(context, startTag, level.getSeed());
                if (start != null && start.isValid()) {
                    ChunkStatus status = ChunkStatus.byName(entry.getValue().getString("Status"));
                    var kind = status != null && !status.isOrAfter(ChunkStatus.FEATURES)
                        ? IslandChart.Kind.STATION_PLANNED : IslandChart.Kind.STATION;
                    put(stations, entry.getKey(), start.getBoundingBox().getCenter(), kind, x, z, radius);
                }
            }
        }
        candidates.removeIf(chunk -> hasSavedStarts(saved.get(chunk.toLong())));
        if (candidates.isEmpty()) {
            return List.copyOf(stations.values());
        }
        var templates = level.getStructureManager();
        warmVillageTemplates(templates);
        var cache = predictionCache(level);
        var planned = PLANNER.submit(() -> candidates.parallelStream()
            .map(chunk -> {
                long key = chunk.toLong();
                var predicted = cache.get(key);
                if (predicted == null) {
                    // Build the layout outside the map lock. Nearby chunks can hash to the same slot.
                    StructureStart start = village.generate(registry, generator, generator.getBiomeSource(), randomState,
                        templates, level.getSeed(), chunk, 0, level, village.biomes()::contains);
                    predicted = start.isValid() ? Optional.of(start.getBoundingBox().getCenter()) : Optional.empty();
                    cache.putIfAbsent(key, predicted);
                }
                return Map.entry(key, predicted);
            })
            .filter(entry -> entry.getValue().isPresent()).toList()).join();
        for (var entry : planned) {
            put(stations, entry.getKey(), entry.getValue().orElseThrow(), IslandChart.Kind.STATION_PLANNED, x, z, radius);
        }
        return List.copyOf(stations.values());
    }

    private static synchronized void warmVillageTemplates(StructureTemplateManager manager) {
        if (WARM_TEMPLATES.contains(manager)) {
            return;
        }
        // Vanilla palette lookups populate a regular HashMap. Initialize the entries used by
        // the station's jigsaw pools and floor scans before multiple preview workers use them.
        manager.listTemplates().filter(id -> id.getPath().startsWith("village/")).distinct().forEach(id -> {
            var template = manager.getOrCreate(id);
            template.filterBlocks(BlockPos.ZERO, new StructurePlaceSettings(), Blocks.JIGSAW);
        });
        WARM_TEMPLATES.add(manager);
    }

    private static synchronized Map<Long, Optional<BlockPos>> predictionCache(ServerLevel level) {
        var cache = PREDICTIONS.computeIfAbsent(level, ignored -> new ConcurrentHashMap<>());
        if (cache.size() > MAX_CACHED_CANDIDATES) {
            cache = new ConcurrentHashMap<>();
            PREDICTIONS.put(level, cache);
        }
        return cache;
    }

    private static boolean hasSavedStarts(CompoundTag data) {
        if (data == null || data.isEmpty()) {
            return false;
        }
        ChunkStatus status = ChunkStatus.byName(data.getString("Status"));
        return status == null || status.isOrAfter(ChunkStatus.STRUCTURE_STARTS);
    }

    private static void put(Map<Long, IslandChart.Node> stations, long chunk, BlockPos position,
                            IslandChart.Kind kind, int x, int z, int radius) {
        IslandBand band = IslandBand.at(position.getY());
        long dx = (long) position.getX() - x;
        long dz = (long) position.getZ() - z;
        if (band != IslandBand.GROUND && dx >= -radius && dx < radius && dz >= -radius && dz < radius) {
            stations.put(chunk, new IslandChart.Node(position, band, kind, 1, false, chunk));
        }
    }

    private static Map<Long, CompoundTag> readSavedCandidates(ServerLevel level, List<ChunkPos> candidates)
        throws IOException {
        Path root = level.getServer().getWorldPath(LevelResource.ROOT);
        Path region = DimensionType.getStorageFolder(level.dimension(), root).resolve("region");
        Map<Long, ByteBuffer> headers = new HashMap<>();
        Map<Long, CompoundTag> saved = new ConcurrentHashMap<>();
        var scans = new ArrayList<CompletableFuture<Void>>(SCAN_BATCH);
        for (ChunkPos chunk : candidates) {
            int rx = chunk.x >> 5;
            int rz = chunk.z >> 5;
            long key = ChunkPos.asLong(rx, rz);
            ByteBuffer header = headers.get(key);
            if (header == null) {
                Path path = region.resolve("r." + rx + "." + rz + ".mca");
                header = ByteBuffer.allocate(Files.isRegularFile(path) ? 4096 : 0);
                if (header.hasRemaining()) {
                    try (var channel = FileChannel.open(path)) {
                        while (header.hasRemaining() && channel.read(header) > 0) {
                        }
                    }
                }
                header.flip();
                headers.put(key, header);
            }
            int offset = ((chunk.z & 31) * 32 + (chunk.x & 31)) * Integer.BYTES;
            if (offset > header.limit() - Integer.BYTES || header.getInt(offset) == 0) {
                continue;
            }
            var visitor = new CollectFields(STATUS, START);
            scans.add(level.getChunkSource().chunkScanner().scanChunk(chunk, visitor).thenRun(() -> {
                if (visitor.getResult() instanceof CompoundTag data) {
                    saved.put(chunk.toLong(), data);
                }
            }));
            if (scans.size() == SCAN_BATCH) {
                CompletableFuture.allOf(scans.toArray(CompletableFuture[]::new)).join();
                scans.clear();
            }
        }
        CompletableFuture.allOf(scans.toArray(CompletableFuture[]::new)).join();
        return saved;
    }
}
