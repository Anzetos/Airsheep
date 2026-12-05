package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;

final class StationVillage extends Structure {
    static final MapCodec<StationVillage> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        settingsCodec(instance),
        StructureTemplatePool.CODEC.fieldOf("start_pool").forGetter(station -> station.startPool)
    ).apply(instance, StationVillage::new));

    private static final int[] CENTER_OFFSETS = {-12, 0, 12};
    private static final int[] FOOTPRINT = {-12, -6, 0, 6, 12};
    private static final int MAX_SITE_SLOPE = 10;
    private static final int VANILLA_DEPTH = 6;
    private static final int VANILLA_RADIUS = 80;
    private static final int SMALL_DEPTH = 3;
    private static final int SMALL_RADIUS = 32;
    private final Holder<StructureTemplatePool> startPool;

    private StationVillage(StructureSettings settings, Holder<StructureTemplatePool> startPool) {
        super(settings);
        this.startPool = startPool;
    }

    static List<StructureStart> startsIn(WorldGenRegion region, ChunkPos chunk) {
        var village = region.registryAccess().registryOrThrow(Registries.STRUCTURE).get(StationAtlas.VILLAGE);
        var structures = region.getLevel().structureManager().forWorldGenRegion(region);
        return structures.startsForStructure(chunk, structure -> structure == village);
    }

    @Override
    public StructureType<?> type() {
        return IslandSpawn.STATION_VILLAGE.get();
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        int chunkX = context.chunkPos().getMiddleBlockX();
        int chunkZ = context.chunkPos().getMiddleBlockZ();
        var router = context.randomState().router();
        DensityFunction exterior = router.initialDensityWithoutJaggedness();
        var candidates = new ArrayList<Site>();
        for (int dx : CENTER_OFFSETS) {
            for (int dz : CENTER_OFFSETS) {
                int x = chunkX + dx;
                int z = chunkZ + dz;
                IslandBand band = islandAt(exterior, x, z);
                if (band == null) {
                    continue;
                }
                int slope = stationSlope(exterior, band, x, z);
                if (slope <= MAX_SITE_SLOPE) {
                    candidates.add(new Site(x, z, band, slope));
                }
            }
        }
        candidates.sort(Comparator.comparingInt(Site::slope));
        for (Site site : candidates.stream().limit(3).toList()) {
            var terrain = new StationTerrain(router.finalDensity(), site.band);
            int y = terrain.surface(new BlockPos(site.x, site.band.center(), site.z));
            if (y == StationTerrain.NO_SURFACE) {
                continue;
            }
            var style = style(context, site, y);
            var pool = style.equals("plains") ? startPool
                : context.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL).getHolderOrThrow(
                    ResourceKey.create(Registries.TEMPLATE_POOL,
                        ResourceLocation.withDefaultNamespace("village/" + style + "/town_centers")));
            if (hasRoomForFullVillage(terrain, site, y)) {
                var full = placeVillage(context, terrain, site, pool, VANILLA_DEPTH, VANILLA_RADIUS);
                if (full.isPresent()) {
                    return full;
                }
            }
            var compact = placeVillage(context, terrain, site, pool, SMALL_DEPTH, SMALL_RADIUS);
            if (compact.isPresent()) {
                return compact;
            }
        }
        return Optional.empty();
    }

    private record Site(int x, int z, IslandBand band, int slope) {}

    private static String style(GenerationContext context, Site site, int y) {
        var biome = context.biomeSource().getNoiseBiome(QuartPos.fromBlock(site.x), QuartPos.fromBlock(y),
            QuartPos.fromBlock(site.z), context.randomState().sampler());
        String name = biome.unwrapKey().map(key -> key.location().getPath()).orElse("");
        if (name.startsWith("native/")) {
            name = name.substring(name.indexOf('/', 7) + 1);
        }
        return switch (name) {
            case "desert", "badlands", "eroded_badlands", "wooded_badlands" -> "desert";
            case "savanna", "savanna_plateau", "windswept_savanna" -> "savanna";
            case "taiga", "grove", "alpine_taiga", "forest", "birch_forest", "old_growth_birch_forest",
                 "old_growth_pine_taiga", "old_growth_spruce_taiga", "dark_forest" -> "taiga";
            case "snowy_plains", "snowy_taiga", "snowy_slopes", "frozen_peaks", "jagged_peaks",
                 "stony_peaks", "windswept", "windswept_hills" -> "snowy";
            default -> "plains";
        };
    }

    private static Optional<GenerationStub> placeVillage(GenerationContext context, StationTerrain terrain, Site site,
                                                          Holder<StructureTemplatePool> pool, int depth, int radius) {
        return JigsawPlacement.addPieces(context, pool, Optional.empty(), depth,
            new BlockPos(site.x, 0, site.z), true, Optional.of(Heightmap.Types.WORLD_SURFACE_WG), radius,
            PoolAliasLookup.EMPTY, DimensionPadding.ZERO, LiquidSettings.APPLY_WATERLOGGING)
            .flatMap(stub -> {
                var builder = stub.getPiecesBuilder();
                var pieces = builder.build().pieces();
                if (!fitsIsland(terrain, pieces)) {
                    return Optional.empty();
                }
                return Optional.of(new GenerationStub(stub.position(), com.mojang.datafixers.util.Either.right(builder)));
            });
    }

    private static boolean fitsIsland(StationTerrain terrain, List<StructurePiece> pieces) {
        int buildings = 0;
        int roads = 0;
        for (int i = 0; i < pieces.size(); i++) {
            if (!(pieces.get(i) instanceof PoolElementStructurePiece piece)) {
                return false;
            }
            var box = piece.getBoundingBox();
            boolean street = piece.getElement().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING;
            if (street) {
                if (!terrain.suitable(box, 1, 12)) {
                    return false;
                }
                roads++;
                continue;
            }
            if (!terrain.suitable(box, 2, 7) || !terrain.fitsFoundation(box, piece.getGroundLevelDelta())) {
                return false;
            }
            if (i > 0 && box.getXSpan() >= 5 && box.getZSpan() >= 5 && box.getYSpan() >= 4) {
                buildings++;
            }
        }
        return roads > 0 && buildings > 0;
    }

    private static boolean hasRoomForFullVillage(StationTerrain terrain, Site site, int y) {
        for (int dz = -56; dz <= 56; dz += 28) {
            for (int dx = -56; dx <= 56; dx += 28) {
                int ground = terrain.surface(new BlockPos(site.x + dx, y, site.z + dz));
                if (ground == StationTerrain.NO_SURFACE || Math.abs(ground - y) > 9) {
                    return false;
                }
            }
        }
        return true;
    }

    private static IslandBand islandAt(DensityFunction density, int x, int z) {
        for (IslandBand band : IslandBand.spawnOrder()) {
            if (containsRock(density, x, band.terrainSampleY(), z)) {
                return band;
            }
        }
        return null;
    }

    private static int stationSlope(DensityFunction density, IslandBand band, int x, int z) {
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        for (int dx : FOOTPRINT) {
            for (int dz : FOOTPRINT) {
                int wx = x + dx;
                int wz = z + dz;
                int low = band.terrainSampleY();
                int high = band.center() + IslandBand.MAX_SURFACE_OFFSET;
                if (!containsRock(density, wx, low, wz)) {
                    return Integer.MAX_VALUE;
                }
                while (high - low > 1) {
                    int at = (low + high) >> 1;
                    if (containsRock(density, wx, at, wz)) {
                        low = at;
                    } else {
                        high = at;
                    }
                }
                lowest = Math.min(lowest, high);
                highest = Math.max(highest, high);
                if (highest - lowest > MAX_SITE_SLOPE) {
                    return Integer.MAX_VALUE;
                }
            }
        }
        return highest - lowest;
    }

    private static boolean containsRock(DensityFunction density, int x, int y, int z) {
        return density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0;
    }
}
