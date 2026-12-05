package com.airsheep.worldgen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

final class IslandChart {
    private static final int LARGE_AREA = 4096;
    private static final int CLUSTER_GAP = 48;

    enum Kind {
        LARGE, GROUP, SINGLE, STATION
    }

    record Sample(BlockPos position, IslandBand band, boolean dry) {}

    record Node(BlockPos position, IslandBand band, Kind kind, int members, boolean partial) {}

    private record Part(List<Sample> cells, IslandBand band, boolean partial,
                        int west, int east, int north, int south) {
        boolean isLarge(int step) {
            return cells.size() * step * step >= LARGE_AREA;
        }

        boolean near(Part other) {
            int dx = Math.max(0, Math.max(west - other.east, other.west - east));
            int dz = Math.max(0, Math.max(north - other.south, other.north - south));
            return band == other.band && dx * dx + dz * dz <= CLUSTER_GAP * CLUSTER_GAP;
        }
    }

    @FunctionalInterface
    interface Coverage {
        boolean contains(int x, int z);
    }

    static List<Node> nodes(List<Sample> samples, int step, Coverage coverage, BiPredicate<Sample, Sample> joins) {
        Map<Long, Sample> remaining = new LinkedHashMap<>();
        for (Sample sample : samples) {
            remaining.put(key(sample.position), sample);
        }
        List<Part> small = new ArrayList<>();
        List<Node> result = new ArrayList<>();
        while (!remaining.isEmpty()) {
            Part part = island(remaining, step, coverage, joins);
            if (part.isLarge(step)) {
                result.add(node(List.of(part), Kind.LARGE));
            } else {
                small.add(part);
            }
        }
        Set<Integer> grouped = new HashSet<>();
        for (int i = 0; i < small.size(); i++) {
            if (!grouped.add(i)) {
                continue;
            }
            List<Part> group = new ArrayList<>();
            group.add(small.get(i));
            for (int j = 0; j < group.size(); j++) {
                Part current = group.get(j);
                for (int k = i + 1; k < small.size(); k++) {
                    if (!grouped.contains(k) && current.near(small.get(k))) {
                        grouped.add(k);
                        group.add(small.get(k));
                    }
                }
            }
            result.add(node(group, group.size() == 1 ? Kind.SINGLE : Kind.GROUP));
        }
        return result;
    }

    private static Part island(Map<Long, Sample> remaining, int step, Coverage coverage,
                               BiPredicate<Sample, Sample> joins) {
        Sample first = remaining.values().iterator().next();
        remaining.remove(key(first.position));
        List<Sample> cells = new ArrayList<>();
        ArrayDeque<Sample> pending = new ArrayDeque<>();
        pending.add(first);
        int west = first.position.getX();
        int east = west;
        int north = first.position.getZ();
        int south = north;
        boolean partial = false;
        while (!pending.isEmpty()) {
            Sample current = pending.removeFirst();
            cells.add(current);
            int x = current.position.getX();
            int z = current.position.getZ();
            west = Math.min(west, x);
            east = Math.max(east, x);
            north = Math.min(north, z);
            south = Math.max(south, z);
            for (int dz = -step; dz <= step; dz += step) {
                for (int dx = -step; dx <= step; dx += step) {
                    if ((dx == 0) == (dz == 0)) {
                        continue;
                    }
                    int nx = x + dx;
                    int nz = z + dz;
                    partial |= !coverage.contains(nx, nz);
                    long neighborKey = ChunkPos.asLong(nx, nz);
                    Sample neighbor = remaining.get(neighborKey);
                    if (neighbor != null && neighbor.band == first.band && joins.test(current, neighbor)) {
                        pending.add(remaining.remove(neighborKey));
                    }
                }
            }
        }
        return new Part(cells, first.band, partial, west, east, north, south);
    }

    private static Node node(List<Part> parts, Kind kind) {
        var points = parts.stream().flatMap(part -> part.cells.stream()).toList();
        double x = points.stream().mapToInt(sample -> sample.position.getX()).average().orElseThrow();
        double z = points.stream().mapToInt(sample -> sample.position.getZ()).average().orElseThrow();
        // Anchor the marker and teleport to actual island terrain, never a centroid over a gap.
        BlockPos position = points.stream().min(Comparator.comparing((Sample sample) -> !sample.dry)
            .thenComparingDouble(sample -> Math.pow(sample.position.getX() - x, 2)
                + Math.pow(sample.position.getZ() - z, 2))).orElseThrow().position;
        return new Node(position, parts.getFirst().band, kind, parts.size(), parts.stream().anyMatch(Part::partial));
    }

    private static long key(BlockPos position) {
        return ChunkPos.asLong(position.getX(), position.getZ());
    }
}
