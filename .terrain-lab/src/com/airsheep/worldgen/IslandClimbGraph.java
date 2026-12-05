package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;

/** Candidate connections between the actual terrain generator's island anchors. */
final class IslandClimbGraph {
    private static final int ANCHOR_SPACING = 1536;
    private static final int MAX_HORIZONTAL = 1728;
    private static final int MAX_DISTANCE_SQUARED = MAX_HORIZONTAL * MAX_HORIZONTAL;
    static final IslandClimbGraph EMPTY = new IslandClimbGraph(List.of());

    record Leg(IslandChart.Node from, IslandChart.Node to) {
        int horizontal() {
            return (int) Math.round(Math.sqrt(horizontalSquared(from, to)));
        }

        int rise() {
            return to.position().getY() - from.position().getY();
        }
    }

    private record Region(IslandBand band, int x, int z) {
        static Region of(IslandChart.Node node) {
            BlockPos pos = node.position();
            return new Region(node.band(), Math.floorDiv(pos.getX(), ANCHOR_SPACING),
                Math.floorDiv(pos.getZ(), ANCHOR_SPACING));
        }

        int preference(IslandChart.Node node) {
            int middleX = x * ANCHOR_SPACING + ANCHOR_SPACING / 2;
            int middleZ = z * ANCHOR_SPACING + ANCHOR_SPACING / 2;
            int dx = node.position().getX() - middleX;
            int dz = node.position().getZ() - middleZ;
            return dx * dx + dz * dz + (node.kind() == IslandChart.Kind.LARGE ? 0 : 2 * ANCHOR_SPACING * ANCHOR_SPACING);
        }
    }

    final List<Leg> legs;
    private final Map<IslandChart.Node, Leg> primary = new HashMap<>();
    private final Map<IslandChart.Node, List<Leg>> adjacent = new HashMap<>();

    private IslandClimbGraph(List<Leg> legs) {
        this.legs = List.copyOf(legs);
        for (Leg leg : legs) {
            primary.putIfAbsent(leg.to, leg);
            adjacent.computeIfAbsent(leg.from, node -> new ArrayList<>()).add(leg);
            adjacent.computeIfAbsent(leg.to, node -> new ArrayList<>()).add(leg);
        }
    }

    static IslandClimbGraph build(List<IslandChart.Node> nodes) {
        Map<Region, IslandChart.Node> anchors = new LinkedHashMap<>();
        for (var node : nodes) {
            if (node.kind().isStation() || node.kind() == IslandChart.Kind.SINGLE) {
                continue;
            }
            Region region = Region.of(node);
            anchors.merge(region, node, (a, b) -> region.preference(a) <= region.preference(b) ? a : b);
        }
        List<Leg> legs = new ArrayList<>();
        var reachable = new HashSet<IslandChart.Node>();
        for (var upper : anchors.values().stream().sorted(Comparator.comparing(IslandChart.Node::band)).toList()) {
            if (upper.band() == IslandBand.LOW) {
                reachable.add(upper);
                continue;
            }
            BlockPos pos = upper.position();
            var lowerBand = IslandBand.values()[upper.band().ordinal() - 1];
            int minX = Math.floorDiv(pos.getX() - MAX_HORIZONTAL, ANCHOR_SPACING);
            int maxX = Math.floorDiv(pos.getX() + MAX_HORIZONTAL, ANCHOR_SPACING);
            int minZ = Math.floorDiv(pos.getZ() - MAX_HORIZONTAL, ANCHOR_SPACING);
            int maxZ = Math.floorDiv(pos.getZ() + MAX_HORIZONTAL, ANCHOR_SPACING);
            var candidates = new ArrayList<IslandChart.Node>();
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    var lower = anchors.get(new Region(lowerBand, x, z));
                    if (lower != null && horizontalSquared(lower, upper) <= MAX_DISTANCE_SQUARED) {
                        candidates.add(lower);
                    }
                }
            }
            var nearby = candidates.stream()
                .sorted(Comparator.<IslandChart.Node, Boolean>comparing(lower -> !reachable.contains(lower))
                    .thenComparingLong(lower -> horizontalSquared(lower, upper)))
                .limit(2).toList();
            for (var lower : nearby) {
                legs.add(new Leg(lower, upper));
                if (reachable.contains(lower)) {
                    reachable.add(upper);
                }
            }
        }
        return new IslandClimbGraph(legs);
    }

    List<Leg> adjacent(IslandChart.Node node) {
        return adjacent.getOrDefault(node, List.of());
    }

    List<Leg> chain(Leg selected) {
        var result = new ArrayList<Leg>();
        for (Leg leg = selected; leg != null; leg = primary.get(leg.from)) {
            result.add(leg);
        }
        return result;
    }

    private static long horizontalSquared(IslandChart.Node first, IslandChart.Node second) {
        long dx = (long) first.position().getX() - second.position().getX();
        long dz = (long) first.position().getZ() - second.position().getZ();
        return dx * dx + dz * dz;
    }
}
