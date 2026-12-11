package com.airsheep.skyislands;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiFunction;

import static com.airsheep.skyislands.IslandNoise.*;

/** Independently scattered rocks, with a slow spatial field controlling the local density. */
final class IslandSatellites {
    private static final int TILE_SIZE = 96;
    private static final double COUNT_THRESHOLD = Math.exp(-9);
    private static final double MAX_RIM = 1.28;
    private static final double ROCK_CLEARANCE = 8;

    private record Rock(double x, double y, double z, double radius, double width,
                        double cos, double sin, double phaseA, double phaseB, double relief) {
        double bounds() {
            return Math.max(radius, width) * MAX_RIM;
        }

        IslandLayout.Vertical at(int bx, int bz) {
            double dx = bx - x;
            double dz = bz - z;
            if (Math.abs(dx) > bounds() || Math.abs(dz) > bounds()) return null;
            double u = (dx * cos + dz * sin) / radius;
            double v = (dz * cos - dx * sin) / width;
            double distance = Math.hypot(u, v);
            if (distance >= MAX_RIM) return null;
            double angle = Math.atan2(v, u);
            double inside = 1 + .17 * Math.sin(angle * 3 + phaseA)
                + .11 * Math.cos(angle * 5 - phaseB) - distance;
            if (inside <= 0) return null;
            double rise = relief * Math.sqrt(inside);
            return new IslandLayout.Vertical(y - rise * 1.65, y + rise);
        }
    }

    private final long seed;
    private final PlateAtlas atlas;
    private final BiFunction<Integer, Integer, IslandLayout.Vertical> main;
    private final LinkedHashMap<Long, List<Rock>> tiles = new LinkedHashMap<>(32, .75f, true);
    private final ThreadLocal<Neighborhood> recent = new ThreadLocal<>();

    private record Neighborhood(int x, int z, List<Rock> rocks) {}

    IslandSatellites(long seed, PlateAtlas atlas, BiFunction<Integer, Integer, IslandLayout.Vertical> main) {
        this.seed = seed;
        this.atlas = atlas;
        this.main = main;
    }

    List<IslandLayout.Vertical> at(int x, int z) {
        int cx = Math.floorDiv(x, TILE_SIZE);
        int cz = Math.floorDiv(z, TILE_SIZE);
        Neighborhood neighborhood = recent.get();
        if (neighborhood == null || neighborhood.x != cx || neighborhood.z != cz) {
            var rocks = new ArrayList<Rock>();
            for (int j = cz - 1; j <= cz + 1; j++) {
                for (int i = cx - 1; i <= cx + 1; i++) rocks.addAll(tile(i, j));
            }
            neighborhood = new Neighborhood(cx, cz, rocks);
            recent.set(neighborhood);
        }

        List<IslandLayout.Vertical> columns = null;
        for (Rock rock : neighborhood.rocks) {
            var column = rock.at(x, z);
            if (column == null) continue;
            if (columns == null) columns = new ArrayList<>(2);
            columns.add(column);
        }
        return columns == null ? List.of() : List.copyOf(columns);
    }

    private synchronized List<Rock> tile(int i, int j) {
        long key = (long) i << 32 | j & 0xffffffffL;
        var result = tiles.computeIfAbsent(key, ignored -> scatter(i, j));
        if (tiles.size() > 128) tiles.pollFirstEntry();
        return result;
    }

    private List<Rock> scatter(int i, int j) {
        long tileKey = IslandNoise.at(seed + 63, i, j);
        double product = unit(tileKey);
        ArrayList<Rock> rocks = new ArrayList<>(4);
        // A Poisson count and uniform positions leave the storage grid invisible.
        for (int n = 0; product > COUNT_THRESHOLD; n++) {
            long key = mix(tileKey + 317 * (n + 1L));
            product *= unit(key + 1);
            double x = (i + unit(key + 2)) * TILE_SIZE;
            double z = (j + unit(key + 3)) * TILE_SIZE;
            var plate = atlas.sample((int) Math.floor(x), (int) Math.floor(z));
            double district = .73 * noise(seed + 61, x, z, 430) + .27 * noise(seed + 62, x, z, 133);
            double activity = clamp((district + .27) / .66, 0, 1);
            double density = plate.plate() == null ? .61 : plate.edge() < 32 ? .61 : .48;
            if (unit(key + 4) >= density * activity) continue;

            double radius = 5 + 24 * Math.pow(unit(key + 5), plate.marine() ? 1.40 : 1.63);
            double angle = Math.PI * 2 * unit(key + 6);
            Rock rock = new Rock(x, altitude(key, plate), z, radius, radius * (.58 + .55 * unit(key + 7)),
                Math.cos(angle), Math.sin(angle), 7 * unit(key + 8), 7 * unit(key + 9),
                radius * (.22 + .32 * unit(key + 10)));
            if (clearOfMain(rock)) rocks.add(rock);
        }
        return List.copyOf(rocks);
    }

    private static double altitude(long key, PlateAtlas.Sample sample) {
        if (sample.plate() == null) return 22 + 380 * unit(key + 11);
        double mean = sample.plate().mean();
        boolean up = unit(key + 12) < .50;
        double room = up ? IslandLayout.SKY_LIMIT - 29 - mean : mean - IslandLayout.GROUND_LIMIT - 39;
        double offset = 40 + (Math.min(room, 134) - 40) * unit(key + 11);
        return up ? mean + offset : mean - offset;
    }

    private boolean clearOfMain(Rock rock) {
        double bounds = rock.bounds();
        for (int z = (int) Math.ceil(rock.z - bounds); z <= rock.z + bounds; z++) {
            for (int x = (int) Math.ceil(rock.x - bounds); x <= rock.x + bounds; x++) {
                var column = rock.at(x, z);
                if (column == null) continue;
                var land = main.apply(x, z);
                if (land != null && column.top() + ROCK_CLEARANCE > land.bottom()
                    && column.bottom() - ROCK_CLEARANCE < land.top()) return false;
            }
        }
        return true;
    }
}
