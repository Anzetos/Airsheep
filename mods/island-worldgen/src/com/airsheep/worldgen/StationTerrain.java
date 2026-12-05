package com.airsheep.worldgen;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** Samples a station plot on the same interpolation lattice as the island noise generator. */
final class StationTerrain {
    static final int NO_SURFACE = Integer.MIN_VALUE;
    private static final int CELL = 8;
    private final DensityFunction density;
    private final IslandBand band;
    private final Map<Long, Double> lattice = new HashMap<>();
    private final Map<Long, Integer> surfaces = new HashMap<>();

    StationTerrain(DensityFunction density, IslandBand band) {
        this.density = density;
        this.band = band;
    }

    int surface(BlockPos pos) {
        int x = pos.getX(), z = pos.getZ();
        return surfaces.computeIfAbsent(ChunkPos.asLong(x, z), ignored -> column(x, z));
    }

    boolean suitable(BoundingBox box, int setback, int relief) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        int west = box.minX() - setback;
        int east = box.maxX() + setback;
        int north = box.minZ() - setback;
        int south = box.maxZ() + setback;
        for (int x = west; x <= east; x += 2) {
            for (int z = north; z <= south; z += 2) {
                var pos = new BlockPos(x, 0, z);
                int y = surface(pos);
                if (y == NO_SURFACE
                    || (x < east && Math.abs((long) y - surface(pos.east())) > 2)
                    || (z < south && Math.abs((long) y - surface(pos.south())) > 2)) {
                    return false;
                }
                min = Math.min(min, y);
                max = Math.max(max, y);
                if (max - min > relief) {
                    return false;
                }
            }
        }
        return true;
    }

    boolean fitsFoundation(BoundingBox box, int groundLevelDelta) {
        int floor = box.minY() + groundLevelDelta - 1;
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                int ground = surface(new BlockPos(x, floor, z));
                if (ground == NO_SURFACE || ground > floor + 1 || ground < floor - 2) {
                    return false;
                }
            }
        }
        return true;
    }

    private int column(int x, int z) {
        int x0 = Math.floorDiv(x, CELL) * CELL;
        int z0 = Math.floorDiv(z, CELL) * CELL;
        double tx = (double) (x - x0) / CELL;
        double tz = (double) (z - z0) / CELL;
        int ceiling = Math.ceilDiv(band.center() + IslandBand.MAX_SURFACE_OFFSET, CELL) * CELL;
        double upper = plane(x0, ceiling, z0, tx, tz);
        for (int y = ceiling - CELL; y >= band.center() - 48; y -= CELL) {
            double lower = plane(x0, y, z0, tx, tz);
            if (lower > 0 || upper > 0) {
                for (int dy = CELL - 1; dy >= 0; dy--) {
                    if (Mth.lerp((double) dy / CELL, lower, upper) > 0) {
                        return y + dy;
                    }
                }
            }
            upper = lower;
        }
        return NO_SURFACE;
    }

    private double plane(int x, int y, int z, double tx, double tz) {
        return Mth.lerp(tz, Mth.lerp(tx, point(x, y, z), point(x + CELL, y, z)),
            Mth.lerp(tx, point(x, y, z + CELL), point(x + CELL, y, z + CELL)));
    }

    private double point(int x, int y, int z) {
        return lattice.computeIfAbsent(BlockPos.asLong(x, y, z), ignored ->
            density.compute(new DensityFunction.SinglePointContext(x, y, z)));
    }
}
