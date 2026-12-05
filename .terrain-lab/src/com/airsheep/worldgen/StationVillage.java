package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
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

    private static final ResourceKey<StructureTemplatePool> STATION_HOUSES = ResourceKey.create(
        Registries.TEMPLATE_POOL, ResourceLocation.fromNamespaceAndPath("island_test", "station_houses"));
    private static final int MAX_DISTANCE = 29;
    private static final int PREVIEW_SIZE = 3;
    private static final int[] HOUSE_OFFSETS = {-24, -16, -8, 0, 8, 16, 24};
    private static final int[] CENTER_OFFSETS = {-8, 0, 8};
    private static final int[] FOOTPRINT = {-12, 0, 12};
    private final Holder<StructureTemplatePool> startPool;

    private StationVillage(StructureSettings settings, Holder<StructureTemplatePool> startPool) {
        super(settings);
        this.startPool = startPool;
    }

    @Override
    public StructureType<?> type() {
        return IslandSpawn.STATION_VILLAGE.get();
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        int chunkX = context.chunkPos().getMiddleBlockX();
        int chunkZ = context.chunkPos().getMiddleBlockZ();
        DensityFunction density = context.randomState().router().finalDensity();
        var candidates = new ArrayList<Site>();
        for (int dx : CENTER_OFFSETS) {
            for (int dz : CENTER_OFFSETS) {
                int x = chunkX + dx;
                int z = chunkZ + dz;
                IslandBand band = islandAt(density, x, z);
                if (band == null) {
                    continue;
                }
                int slope = stationSlope(density, band, x, z);
                if (slope <= 15) {
                    candidates.add(new Site(x, z, band, slope));
                }
            }
        }
        candidates.sort(Comparator.comparingInt(Site::slope));
        for (Site site : candidates.stream().limit(3).toList()) {
            var village = placeVillage(context, density, site);
            if (village.isPresent()) {
                return village;
            }
        }
        return Optional.empty();
    }

    private record Site(int x, int z, IslandBand band, int slope) {}

    private Optional<GenerationStub> placeVillage(GenerationContext context, DensityFunction density, Site site) {
        return JigsawPlacement.addPieces(context, startPool, Optional.empty(), PREVIEW_SIZE,
            new BlockPos(site.x, 0, site.z), false, Optional.of(Heightmap.Types.WORLD_SURFACE_WG), MAX_DISTANCE,
            PoolAliasLookup.EMPTY, DimensionPadding.ZERO, LiquidSettings.APPLY_WATERLOGGING)
            .flatMap(stub -> {
                var pieces = new ArrayList<>(connectedGroundedPieces(density, site.band, stub.getPiecesBuilder().build().pieces()));
                if (pieces.isEmpty()) {
                    return Optional.empty();
                }
                BlockPos plaza = pieces.getFirst().getBoundingBox().getCenter();
                List<StationLot> lots = addHouses(context, density, site.band, pieces, plaza);
                if (lots.size() < 2) {
                    return Optional.empty();
                }
                var builder = new StructurePiecesBuilder();
                lots.forEach(builder::addPiece);
                pieces.forEach(builder::addPiece);
                return Optional.of(new GenerationStub(stub.position(), Either.right(builder)));
            });
    }

    private static List<StructurePiece> connectedGroundedPieces(DensityFunction density, IslandBand band,
                                                                List<StructurePiece> pieces) {
        if (pieces.isEmpty() || !hasSupport(density, band, pieces.getFirst().getBoundingBox())) {
            return List.of();
        }
        var remaining = new ArrayList<>(pieces.subList(1, pieces.size()).stream()
            .filter(piece -> hasSupport(density, band, piece.getBoundingBox())).toList());
        var connected = new ArrayList<StructurePiece>();
        connected.add(pieces.getFirst());
        for (int i = 0; i < connected.size(); i++) {
            var anchor = connected.get(i).getBoundingBox();
            for (var it = remaining.iterator(); it.hasNext();) {
                StructurePiece next = it.next();
                if (touches(anchor, next.getBoundingBox())) {
                    connected.add(next);
                    it.remove();
                }
            }
        }
        return connected;
    }

    private static boolean touches(BoundingBox first, BoundingBox second) {
        return horizontalGap(first, second) <= 1;
    }

    private static int horizontalGap(BoundingBox first, BoundingBox second) {
        int x = Math.max(0, Math.max(first.minX() - second.maxX(), second.minX() - first.maxX()));
        int z = Math.max(0, Math.max(first.minZ() - second.maxZ(), second.minZ() - first.maxZ()));
        return x + z;
    }

    private static List<StationLot> addHouses(GenerationContext context, DensityFunction density, IslandBand band,
                                              List<StructurePiece> pieces, BlockPos plaza) {
        StructureTemplatePool pool = context.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL)
            .getHolderOrThrow(STATION_HOUSES).value();
        var templates = context.structureTemplateManager();
        var offsets = new ArrayList<BlockPos>();
        for (int dx : HOUSE_OFFSETS) {
            for (int dz : HOUSE_OFFSETS) {
                if (Math.abs(dx) + Math.abs(dz) <= 36) {
                    offsets.add(new BlockPos(dx, 0, dz));
                }
            }
        }
        offsets.sort(Comparator.comparingInt(pos -> Math.abs(pos.getX()) + Math.abs(pos.getZ())));
        var lots = new ArrayList<StationLot>();
        for (BlockPos offset : offsets) {
            int x = plaza.getX() + offset.getX();
            int z = plaza.getZ() + offset.getZ();
            Rotation rotation = frontRotation(offset.getX(), offset.getZ());
            var element = pool.getRandomTemplate(context.random());
            var dimensions = element.getBoundingBox(templates, BlockPos.ZERO, rotation);
            int wx = x - dimensions.getCenter().getX();
            int wz = z - dimensions.getCenter().getZ();
            int floor = surfaceY(density, band, x, z);
            var anchor = new BlockPos(wx, floor - 1, wz);
            var box = element.getBoundingBox(templates, anchor, rotation);
            BlockPos door = anchor.offset(new BlockPos(0, 0, 3).rotate(rotation));
            Direction front = rotation.rotate(Direction.WEST);
            BlockPos approach = door.relative(front, StationLot.APPROACH_LENGTH);
            var lot = new StationLot(box, door, front);
            if (pieces.stream().anyMatch(piece -> horizontalGap(piece.getBoundingBox(), box) < 2)
                || lots.stream().anyMatch(existing -> horizontalGap(existing.getBoundingBox(), box) == 0
                    || horizontalGap(lot.getBoundingBox(), existing.houseBounds()) == 0)
                || !hasSupport(density, band, box) || !suitableLot(density, band, box, approach, floor)) {
                continue;
            }
            pieces.add(new PoolElementStructurePiece(templates, element, anchor,
                element.getGroundLevelDelta(), rotation, box, LiquidSettings.APPLY_WATERLOGGING));
            lots.add(lot);
            if (lots.size() == 4) {
                break;
            }
        }
        return lots;
    }

    private static Rotation frontRotation(int dx, int dz) {
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx >= 0 ? Rotation.NONE : Rotation.CLOCKWISE_180;
        }
        return dz >= 0 ? Rotation.CLOCKWISE_90 : Rotation.COUNTERCLOCKWISE_90;
    }

    private static boolean suitableLot(DensityFunction density, IslandBand band, BoundingBox box,
                                       BlockPos approach, int floor) {
        for (int x : new int[]{box.minX(), box.getCenter().getX(), box.maxX()}) {
            for (int z : new int[]{box.minZ(), box.getCenter().getZ(), box.maxZ()}) {
                int top = surfaceY(density, band, x, z);
                if (top < floor - 4 || top > floor + 2) {
                    return false;
                }
            }
        }
        return Math.abs(surfaceY(density, band, approach.getX(), approach.getZ()) - floor) <= 3
            && containsRock(density, approach.getX(), band.center() - 8, approach.getZ());
    }

    private static int surfaceY(DensityFunction density, IslandBand band, int x, int z) {
        int low = band.center() - 8;
        int high = band.center() + 100;
        while (high - low > 1) {
            int at = (low + high) >> 1;
            if (containsRock(density, x, at, z)) {
                low = at;
            } else {
                high = at;
            }
        }
        return high;
    }

    private static IslandBand islandAt(DensityFunction density, int x, int z) {
        for (IslandBand band : IslandBand.spawnOrder()) {
            if (containsRock(density, x, band.center() - 8, z)) {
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
                if (!containsRock(density, wx, band.center() - 8, wz)) {
                    return Integer.MAX_VALUE;
                }
                int top = surfaceY(density, band, wx, wz);
                lowest = Math.min(lowest, top);
                highest = Math.max(highest, top);
            }
        }
        return highest - lowest;
    }

    private static boolean hasSupport(DensityFunction density, IslandBand band, BoundingBox box) {
        int y = band.center() - 8;
        for (int x = box.minX(); x <= box.maxX(); x += 4) {
            for (int z = box.minZ(); z <= box.maxZ(); z += 4) {
                if (!containsRock(density, x, y, z)) {
                    return false;
                }
            }
        }
        return containsRock(density, box.maxX(), y, box.minZ())
            && containsRock(density, box.minX(), y, box.maxZ())
            && containsRock(density, box.maxX(), y, box.maxZ());
    }

    private static boolean containsRock(DensityFunction density, int x, int y, int z) {
        return density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0;
    }
}
