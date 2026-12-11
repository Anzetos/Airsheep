package com.airsheep.skyislands;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.function.BiFunction;

import static com.airsheep.skyislands.IslandNoise.*;

/** Biome plates share continuous coast fields and use irregular regions for oversized fracture plans. */
final class PlateAtlas {
    private static final int STEP = 12;
    private static final int HALO = 68;
    private static final int SIDE = IslandSectors.SPACING + 2 * HALO;
    private static final int NEAR = 5;

    record Plate(long id, double mean, double deviation, IslandFractures.Fragment fracture) {}
    record Sample(String nativeBiome, String surface, Plate plate, double edge, boolean marine,
                  double warpedX, double warpedZ, double sectorEdge, long sectorSeam) {}
    record Beach(double mean, double distance) {}

    private static final class Group {
        final long id;
        final boolean small;
        final boolean partitioned;
        final int[] cells;
        Plate plate;

        Group(long id, boolean small, boolean partitioned, int[] cells) {
            this.id = id;
            this.small = small;
            this.partitioned = partitioned;
            this.cells = cells;
        }
    }

    private final long seed;
    private final IslandSectors sectors;
    private final BiFunction<Integer, Integer, String> vanilla;
    private final LinkedHashMap<Long, Tile> tiles = new LinkedHashMap<>(16, .75f, true);

    PlateAtlas(long seed, BiFunction<Integer, Integer, String> vanilla) {
        this.seed = seed;
        this.sectors = new IslandSectors(seed);
        this.vanilla = vanilla;
    }

    Sample sample(int x, int z) {
        double wx = warpedX(x, z);
        double wz = warpedZ(x, z);
        var sector = sectors.sample(wx / STEP, wz / STEP);
        return tile(sector.site()).sample(wx, wz, sector);
    }

    Beach beach(int x, int z) {
        double wx = warpedX(x, z) / STEP;
        double wz = warpedZ(x, z) / STEP;
        var sector = sectors.sample(wx, wz);
        return tile(sector.site()).beach(wx, wz);
    }

    private double warpedX(int x, int z) {
        return x + 9 * noise(seed + 1, x, z, 81) + 4 * noise(seed + 4, x, z, 31);
    }

    private double warpedZ(int x, int z) {
        return z + 9 * noise(seed + 2, x, z, 81) + 4 * noise(seed + 5, x, z, 31);
    }

    private synchronized Tile tile(IslandSectors.Site site) {
        Tile result = tiles.computeIfAbsent(site.id(), ignored -> new Tile(site));
        if (tiles.size() > 24) tiles.pollFirstEntry();
        return result;
    }

    private static boolean ocean(String biome) {
        return biome.endsWith("ocean");
    }

    static boolean river(String biome) {
        return biome.endsWith("river");
    }

    private static boolean sandy(String biome) {
        return biome.equals("beach");
    }

    private static boolean hasNativeSnow(String biome) {
        // Vanilla 1.21.1 either sets a snow surface or freezes the top layer at base temperature.
        return switch (biome) {
            case "frozen_peaks", "frozen_river", "grove", "ice_spikes", "jagged_peaks",
                 "snowy_beach", "snowy_plains", "snowy_slopes", "snowy_taiga" -> true;
            default -> false;
        };
    }

    private static boolean land(String biome) {
        return !ocean(biome) && !hasNativeSnow(biome) && !river(biome) && !sandy(biome)
            && !biome.equals("stony_shore");
    }

    private final class Tile {
        final IslandSectors.Site site;
        final int startX;
        final int startZ;
        final String[] original = new String[SIDE * SIDE];
        final String[] owners = new String[SIDE * SIDE];
        final boolean[] solid = new boolean[SIDE * SIDE];
        final boolean[] coast = new boolean[SIDE * SIDE];
        final Group[] groups = new Group[SIDE * SIDE];
        final float[] distances = new float[SIDE * SIDE];

        Tile(IslandSectors.Site site) {
            this.site = site;
            startX = site.x() * IslandSectors.SPACING - HALO;
            startZ = site.z() * IslandSectors.SPACING - HALO;
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    original[z * SIDE + x] = vanilla.apply((startX + x) * STEP, (startZ + z) * STEP);
                }
            }
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) classify(x, z);
            }

            var found = new ArrayList<Group>();
            int[] queue = new int[owners.length];
            for (int index = 0; index < owners.length; index++) {
                if (owners[index] != null && groups[index] == null) found.add(connect(index, queue));
            }
            for (int i = 0; i < distances.length; i++) {
                if (solid[i]) distances[i] = (float) nodeDistance(i % SIDE, i / SIDE, groups[i]);
            }
            for (Group group : found) {
                double mean = meanHeight(group.id);
                group.plate = new Plate(group.id, mean, 11 + 3 * unit(group.id + 3), plan(group));
            }
        }

        private void classify(int x, int z) {
            int i = z * SIDE + x;
            String biome = original[i];
            if (ocean(biome) || hasNativeSnow(biome)) return;
            boolean attributed = river(biome) || sandy(biome) || biome.equals("stony_shore") && nearest(x, z, 2, true) != null;
            coast[i] = attributed && biome.equals("stony_shore");
            owners[i] = attributed ? nearest(x, z, NEAR, false) : biome;
            if (owners[i] == null && !river(biome)) owners[i] = biome;
            solid[i] = !river(biome) && !sandy(biome);
            if (!attributed && land(biome)) owners[i] = removeIsolatedLabel(x, z, biome);
        }

        private String removeIsolatedLabel(int x, int z, String biome) {
            if (x == 0 || x == SIDE - 1 || z == 0 || z == SIDE - 1) return biome;
            int index = z * SIDE + x;
            String around = original[index - 1];
            if (around.equals(biome) || !land(around) || !around.equals(original[index + 1])
                || !around.equals(original[index - SIDE]) || !around.equals(original[index + SIDE])) return biome;
            int diagonals = 0;
            for (int dz = -1; dz <= 1; dz += 2) {
                for (int dx = -1; dx <= 1; dx += 2) {
                    if (around.equals(original[index + dz * SIDE + dx])) diagonals++;
                }
            }
            return diagonals >= 3 ? around : biome;
        }

        private String nearest(int x, int z, int radius, boolean findSea) {
            int distance = radius * radius + 1;
            String closest = null;
            for (int dz = Math.max(-radius, -z); dz <= Math.min(radius, SIDE - 1 - z); dz++) {
                for (int dx = Math.max(-radius, -x); dx <= Math.min(radius, SIDE - 1 - x); dx++) {
                    int sq = dx * dx + dz * dz;
                    if (sq >= distance) continue;
                    String name = original[(z + dz) * SIDE + x + dx];
                    if (findSea ? ocean(name) : land(name)) {
                        distance = sq;
                        closest = name;
                    }
                }
            }
            return closest;
        }

        private Group connect(int first, int[] queue) {
            String owner = owners[first];
            Group pending = new Group(0, false, false, null);
            int tail = enqueue(first, 0, owner, pending, queue);
            int left = first % SIDE, right = left, north = first / SIDE, south = north;
            for (int i = 0; i < tail; i++) {
                int p = queue[i];
                int x = p % SIDE, z = p / SIDE;
                left = Math.min(left, x);
                right = Math.max(right, x);
                north = Math.min(north, z);
                south = Math.max(south, z);
                if (x > 0) tail = enqueue(p - 1, tail, owner, pending, queue);
                if (x < SIDE - 1) tail = enqueue(p + 1, tail, owner, pending, queue);
                if (z > 0) tail = enqueue(p - SIDE, tail, owner, pending, queue);
                if (z < SIDE - 1) tail = enqueue(p + SIDE, tail, owner, pending, queue);
            }
            boolean open = left <= NEAR || north <= NEAR || right >= SIDE - 1 - NEAR || south >= SIDE - 1 - NEAR;
            boolean partitioned = open || tail > 920 || Math.max(right - left, south - north) > 52;
            long type = seed ^ owner.hashCode();
            // Subdividing a complete plate changes its fracture plan, not its altitude seed.
            long id = open ? mix(type + 641) : at(type, startX + first % SIDE, startZ + first / SIDE);
            Group group = new Group(id, tail < 14 && !partitioned, partitioned, Arrays.copyOf(queue, tail));
            for (int i = 0; i < tail; i++) groups[queue[i]] = group;
            return group;
        }

        private int enqueue(int index, int count, String owner, Group pending, int[] queue) {
            if (groups[index] == null && owner.equals(owners[index])) {
                groups[index] = pending;
                queue[count++] = index;
            }
            return count;
        }

        private IslandFractures.Fragment plan(Group group) {
            var points = new ArrayList<IslandFractures.Point>();
            for (int i : group.cells) {
                if (!solid[i]) continue;
                int xi = i % SIDE;
                int zi = i / SIDE;
                for (double z = zi + .25; z < zi + 1; z += .5) {
                    for (double x = xi + .25; x < xi + 1; x += .5) {
                        if (smoothEdge(x, z, group) <= 0) continue;
                        if (group.partitioned) {
                            var sector = sectors.sample(startX + x, startZ + z);
                            if (sector.site().id() != site.id() || sector.edge() <= 0) continue;
                        }
                        points.add(new IslandFractures.Point((startX + x) * STEP, (startZ + z) * STEP));
                    }
                }
            }
            long fractureSeed = group.partitioned ? mix(group.id ^ site.id()) : group.id;
            return IslandFractures.split(fractureSeed, points);
        }

        Sample sample(double wx, double wz, IslandSectors.Sample sector) {
            double x = wx / STEP - startX;
            double z = wz / STEP - startZ;
            int index = (int) Math.floor(z) * SIDE + (int) Math.floor(x);
            String raw = original[index];
            Group group = groups[index];
            double edge = solid[index] ? smoothEdge(x, z, group) : -1;
            double sectorEdge = group != null && group.partitioned ? sector.edge() * STEP : Double.POSITIVE_INFINITY;
            String surface = coast[index] ? "edge_" + raw : solid[index] ? owners[index] : raw;
            return new Sample(raw, surface, group == null ? null : group.plate, edge, ocean(raw),
                wx, wz, sectorEdge, sector.seam());
        }

        Beach beach(double wx, double wz) {
            double x = wx - startX;
            double z = wz - startZ;
            int xi = (int) Math.floor(x);
            int zi = (int) Math.floor(z);
            double closest = 2.25 * 2.25;
            Group anchor = null;
            for (int j = zi - 3; j <= zi + 3; j++) {
                for (int i = xi - 3; i <= xi + 3; i++) {
                    int index = j * SIDE + i;
                    if (!sandy(original[index])) continue;
                    double dx = x - i - .5, dz = z - j - .5;
                    double distance = dx * dx + dz * dz;
                    if (distance >= closest) continue;
                    closest = distance;
                    anchor = groups[index];
                }
            }
            return anchor == null ? null : new Beach(anchor.plate.mean(), STEP * Math.sqrt(closest));
        }

        private double smoothEdge(double x, double z, Group group) {
            int xi = (int) Math.floor(x - .5), zi = (int) Math.floor(z - .5);
            if (xi < 0 || zi < 0 || xi + 1 >= SIDE || zi + 1 >= SIDE) return -1;
            double tx = x - xi - .5, tz = z - zi - .5;
            int i = zi * SIDE + xi;
            double a = interpolate(tx, signed(i, group), signed(i + 1, group));
            double b = interpolate(tx, signed(i + SIDE, group), signed(i + SIDE + 1, group));
            return interpolate(tz, a, b);
        }

        private double signed(int index, Group group) {
            if (groups[index] != group) return -STEP * .5 - inset(group);
            if (solid[index]) return distances[index];
            return -STEP * .5 - (river(original[index]) ? 2 : 4);
        }

        private double nodeDistance(int x, int z, Group group) {
            double edge = 6 * STEP;
            for (int j = Math.max(0, z - 3); j <= Math.min(SIDE - 1, z + 3); j++) {
                for (int i = Math.max(0, x - 3); i <= Math.min(SIDE - 1, x + 3); i++) {
                    int index = j * SIDE + i;
                    if (groups[index] == group && solid[index]) continue;
                    double dx = Math.max(0, Math.abs(x - i) - .5);
                    double dz = Math.max(0, Math.abs(z - j) - .5);
                    double pad = groups[index] == group ? river(original[index]) ? 2 : 4 : inset(group);
                    edge = Math.min(edge, Math.hypot(dx, dz) * STEP - pad);
                }
            }
            return edge;
        }
    }

    private static int inset(Group group) {
        return group.small ? 4 : 11;
    }

    private static double interpolate(double t, double a, double b) {
        return a + t * (b - a);
    }

    static double meanHeight(long id) {
        return 44 + 413 * unit(id);
    }
}
