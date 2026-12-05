package com.airsheep.worldgen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

record IslandRiver(List<BlockPos> cuts, Map<BlockPos, Integer> water, BlockPos mouth, int score) {
    private static final int MIN_LENGTH = 6;
    private static final int MAX_LENGTH = 10;
    private static final int MAX_CUT = 4;
    private static final int MAX_FLOW_DISTANCE = 7;
    private static final int[] BENDS = {0, -1, 1};
    private static final Direction[] SIDES = {
        Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST
    };

    static IslandRiver find(WorldGenLevel level, BlockPos origin, Set<BlockPos> lake, int waterY) {
        IslandRiver best = null;
        for (BlockPos mouth : lake.stream().filter(pos -> pos.getY() == waterY).sorted().toList()) {
            for (Direction outward : SIDES) {
                if (lake.contains(mouth.relative(outward))) {
                    continue;
                }
                for (int bend : BENDS) {
                    List<BlockPos> route = trace(level, origin, mouth, outward, bend, lake);
                    for (int length = route.size(); length >= MIN_LENGTH; length--) {
                        Set<BlockPos> bed = new LinkedHashSet<>(route.subList(0, length));
                        BlockPos spring = route.get(length - 1);
                        var plan = enclose(level, origin, lake, bed, spring, mouth);
                        if (plan == null) {
                            continue;
                        }
                        if (best == null || plan.score > best.score) {
                            best = plan;
                        }
                        break;
                    }
                }
            }
        }
        return best;
    }

    private static List<BlockPos> trace(WorldGenLevel level, BlockPos origin, BlockPos mouth,
                                        Direction outward, int bend, Set<BlockPos> lake) {
        List<BlockPos> route = new ArrayList<>(MAX_LENGTH);
        BlockPos current = mouth;
        Direction cross = bend < 0 ? outward.getCounterClockWise() : outward.getClockWise();
        for (int step = 0; step < MAX_LENGTH; step++) {
            current = current.relative(bend != 0 && (step == 2 || step == 5) ? cross : outward);
            if (!canCut(level, origin, current, lake)) {
                break;
            }
            route.add(current);
        }
        return route;
    }

    private static boolean canCut(WorldGenLevel level, BlockPos origin, BlockPos cell, Set<BlockPos> lake) {
        // Keep every write and adjacent read inside the generating chunk's feature radius.
        int x = cell.getX() - origin.getX();
        int z = cell.getZ() - origin.getZ();
        if (x < -15 || x > 30 || z < -15 || z > 30 || lake.contains(cell)) {
            return false;
        }
        int depth = cutDepth(level, cell);
        if (depth < 1 || depth > MAX_CUT || !IslandLakeFeature.isStableBarrier(level, cell.below())) {
            return false;
        }
        for (int dy = 0; dy < depth; dy++) {
            if (!IslandLakeFeature.isStableBarrier(level, cell.above(dy))) {
                return false;
            }
        }
        return true;
    }

    private static IslandRiver enclose(WorldGenLevel level, BlockPos origin, Set<BlockPos> lake,
                                       Set<BlockPos> bed, BlockPos spring, BlockPos mouth) {
        // Widen the middle of a suitable reach without cutting through its outer bank.
        for (BlockPos cell : List.copyOf(bed)) {
            if (cell.distManhattan(mouth) <= 2 || cell.distManhattan(spring) <= 2) {
                continue;
            }
            for (Direction side : SIDES) {
                BlockPos next = cell.relative(side);
                if (!bed.contains(next) && canCut(level, origin, next, lake)
                    && hasBanks(level, lake, bed, next) && bed.size() < 15) {
                    bed.add(next);
                    break;
                }
            }
        }
        List<BlockPos> cuts = new ArrayList<>();
        for (BlockPos cell : bed) {
            if (!hasBanks(level, lake, bed, cell)) {
                return null;
            }
            int depth = cutDepth(level, cell);
            for (int dy = depth - 1; dy >= 0; dy--) {
                BlockPos cut = cell.above(dy);
                if (!level.getFluidState(cut.above()).isEmpty()) {
                    return null;
                }
                for (Direction side : SIDES) {
                    BlockPos neighbor = cut.relative(side);
                    if (!level.getFluidState(neighbor).isEmpty()) {
                        return null;
                    }
                }
                cuts.add(cut);
            }
        }
        Map<BlockPos, Integer> levels = flowLevels(bed, lake, spring);
        if (levels.size() != bed.size()) {
            return null;
        }
        // A supported one-level bed bounds every possible vanilla flow, including new sources.
        // The only open boundary is the lake that passed the independent basin check.
        int score = bed.size() * 5 - cuts.size() + spring.distManhattan(mouth);
        return new IslandRiver(cuts, levels, mouth, score);
    }

    private static Map<BlockPos, Integer> flowLevels(Set<BlockPos> bed, Set<BlockPos> lake, BlockPos spring) {
        Map<BlockPos, Integer> levels = new LinkedHashMap<>();
        ArrayDeque<BlockPos> pending = new ArrayDeque<>();
        levels.put(spring, 0);
        pending.add(spring);
        for (BlockPos cell : bed) {
            if (!levels.containsKey(cell) && touchesLake(lake, cell)) {
                levels.put(cell, 1);
                pending.addLast(cell);
            }
        }
        while (!pending.isEmpty()) {
            BlockPos current = pending.removeFirst();
            int nextLevel = levels.get(current) + 1;
            if (nextLevel <= MAX_FLOW_DISTANCE) {
                for (Direction side : SIDES) {
                    BlockPos next = current.relative(side);
                    if (bed.contains(next) && levels.putIfAbsent(next, nextLevel) == null) {
                        pending.addLast(next);
                    }
                }
            }
        }
        return levels;
    }

    private static boolean touchesLake(Set<BlockPos> lake, BlockPos cell) {
        for (Direction side : SIDES) {
            if (lake.contains(cell.relative(side))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasBanks(WorldGenLevel level, Set<BlockPos> lake, Set<BlockPos> bed, BlockPos cell) {
        for (Direction side : SIDES) {
            BlockPos next = cell.relative(side);
            if (!bed.contains(next) && !lake.contains(next) && !IslandLakeFeature.isStableBarrier(level, next)) {
                return false;
            }
        }
        return true;
    }

    private static int cutDepth(WorldGenLevel level, BlockPos cell) {
        return level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, cell.getX(), cell.getZ()) - cell.getY();
    }

    void place(WorldGenLevel level) {
        for (BlockPos pos : cuts) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        water.forEach((pos, depth) -> {
            level.setBlock(pos, Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, depth), Block.UPDATE_CLIENTS);
            level.scheduleTick(pos, depth == 0 ? Fluids.WATER : Fluids.FLOWING_WATER, 1);
        });
        level.scheduleTick(mouth, Fluids.WATER, 1);
    }
}
