package com.airsheep.worldgen;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

final class IslandShellFeature extends Feature<NoneFeatureConfiguration> {
    private static final int BELOW_LOW_ISLANDS = -1000;
    private static final int MAX_ISLAND_THICKNESS = 256;
    private static final int MAX_SHELL_DEPTH = 5;
    private static final int WORLDGEN_WRITE = 2;
    private static final Direction[] FACES = Direction.values();

    IslandShellFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        WorldGenLevel level = context.level();
        ChunkPos chunkPos = new ChunkPos(context.origin());
        ChunkAccess chunk = level.getChunk(chunkPos.x, chunkPos.z);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos adjacent = new BlockPos.MutableBlockPos();
        boolean placed = false;

        for (int z = chunkPos.getMinBlockZ(); z <= chunkPos.getMaxBlockZ(); z++) {
            for (int x = chunkPos.getMinBlockX(); x <= chunkPos.getMaxBlockX(); x++) {
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15);
                for (int y = Math.max(BELOW_LOW_ISLANDS, top - MAX_ISLAND_THICKNESS); y < top; y++) {
                    pos.set(x, y, z);
                    if (!chunk.getBlockState(pos).is(Blocks.STONE)) {
                        continue;
                    }
                    int limit = Math.min(top, y + MAX_SHELL_DEPTH + 1);
                    for (int innerY = y + 1; innerY < limit; innerY++) {
                        pos.set(x, innerY, z);
                        if (!chunk.getBlockState(pos).is(Blocks.STONE)) {
                            break;
                        }
                        if (fullyCovered(level, pos, adjacent)) {
                            placed |= level.setBlock(pos, Blocks.BEDROCK.defaultBlockState(), WORLDGEN_WRITE);
                            break;
                        }
                    }
                    break;
                }
            }
        }
        return placed;
    }

    private static boolean fullyCovered(WorldGenLevel level, BlockPos pos, BlockPos.MutableBlockPos adjacent) {
        for (Direction face : FACES) {
            adjacent.setWithOffset(pos, face);
            if (!level.getBlockState(adjacent).isSolidRender(level, adjacent)) {
                return false;
            }
        }
        return true;
    }
}
