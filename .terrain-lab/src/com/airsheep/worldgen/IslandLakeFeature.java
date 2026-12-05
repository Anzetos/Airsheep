package com.airsheep.worldgen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

final class IslandLakeFeature extends Feature<NoneFeatureConfiguration> {
    private static final int BELOW_LOW_ISLANDS = -900;
    private static final int RADIUS = 12;
    private static final int MAX_DEPTH = 8;
    private static final int MIN_SURFACE = 14;
    private static final int MAX_VOLUME = 420;
    private static final int[] WATER_HEIGHTS = {4, 2, 1};
    private static final Direction[] FACES = Direction.values();

    IslandLakeFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        if (context.random().nextInt(3) == 0) {
            return false;
        }
        WorldGenLevel level = context.level();
        BlockPos origin = context.origin();
        List<BlockPos> candidates = new ArrayList<>();
        int startX = 2 + context.random().nextInt(3);
        int startZ = 2 + context.random().nextInt(3);
        for (int z = startZ; z < 15; z += 4) {
            for (int x = startX; x < 15; x += 4) {
                int worldX = origin.getX() + x;
                int worldZ = origin.getZ() + z;
                int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, worldX, worldZ);
                if (top > BELOW_LOW_ISLANDS) {
                    candidates.add(new BlockPos(worldX, top, worldZ));
                }
            }
        }
        candidates.sort(Comparator.comparingInt(BlockPos::getY));
        for (int index = 0; index < Math.min(6, candidates.size()); index++) {
            for (int height : WATER_HEIGHTS) {
                Set<BlockPos> lake = findBasin(level, candidates.get(index).above(height - 1));
                if (!lake.isEmpty()) {
                    IslandRiver river = IslandRiver.find(level, origin, lake, candidates.get(index).getY() + height - 1);
                    lake.forEach(pos -> level.setBlock(pos, Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS));
                    if (river != null) {
                        river.place(level);
                    }
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<BlockPos> findBasin(WorldGenLevel level, BlockPos start) {
        if (!level.getBlockState(start).isAir()) {
            return Set.of();
        }
        Set<BlockPos> water = new HashSet<>();
        ArrayDeque<BlockPos> pending = new ArrayDeque<>();
        water.add(start);
        pending.add(start);
        int surface = 1;

        // Follow every route a source can take below the waterline. Every boundary
        // must be solid before the first source is placed.
        while (!pending.isEmpty()) {
            BlockPos current = pending.removeFirst();
            for (Direction face : FACES) {
                BlockPos next = current.relative(face);
                if (next.getY() > start.getY() || water.contains(next)) {
                    continue;
                }
                if (isStableBarrier(level, next)) {
                    continue;
                }
                if (!level.getBlockState(next).isAir()
                    || Math.abs(next.getX() - start.getX()) > RADIUS
                    || Math.abs(next.getZ() - start.getZ()) > RADIUS
                    || start.getY() - next.getY() >= MAX_DEPTH
                    || water.size() >= MAX_VOLUME) {
                    return Set.of();
                }
                if (next.getY() == start.getY()) {
                    surface++;
                }
                water.add(next);
                pending.addLast(next);
            }
        }
        return surface >= MIN_SURFACE ? water : Set.of();
    }

    static boolean isStableBarrier(WorldGenLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        Block block = state.getBlock();
        return state.isSolidRender(level, pos) && !(block instanceof FallingBlock) && !(block instanceof IceBlock);
    }
}
