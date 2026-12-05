package com.airsheep.worldgen;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.neoforged.neoforge.registries.DeferredHolder;

/** The shallow cut and fill beneath one rigid village template. */
final class StationLot extends StructurePiece {
    static final int APPROACH_LENGTH = 4;
    static DeferredHolder<StructurePieceType, StructurePieceType> TYPE;
    private final BoundingBox house;
    private final BlockPos door;
    private final Direction front;

    StationLot(BoundingBox house, BlockPos door, Direction front) {
        super(TYPE.get(), 0, bounds(house, door, front));
        this.house = house;
        this.door = door;
        this.front = front;
    }

    StationLot(CompoundTag tag) {
        super(TYPE.get(), tag);
        int[] pad = tag.getIntArray("house");
        house = new BoundingBox(pad[0], pad[1], pad[2], pad[3], pad[4], pad[5]);
        door = BlockPos.of(tag.getLong("door"));
        front = Direction.from2DDataValue(tag.getInt("front"));
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.putIntArray("house", new int[]{house.minX(), house.minY(), house.minZ(), house.maxX(), house.maxY(), house.maxZ()});
        tag.putLong("door", door.asLong());
        tag.putInt("front", front.get2DDataValue());
    }

    BoundingBox houseBounds() {
        return house;
    }

    private static BoundingBox bounds(BoundingBox house, BlockPos door, Direction front) {
        BlockPos tip = door.relative(front, APPROACH_LENGTH);
        Direction side = front.getClockWise();
        BlockPos left = tip.relative(side);
        BlockPos right = tip.relative(side.getOpposite());
        return new BoundingBox(
            Math.min(house.minX(), Math.min(left.getX(), right.getX())), house.minY() - 6,
            Math.min(house.minZ(), Math.min(left.getZ(), right.getZ())),
            Math.max(house.maxX(), Math.max(left.getX(), right.getX())), house.minY() + 3,
            Math.max(house.maxZ(), Math.max(left.getZ(), right.getZ())));
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                            RandomSource random, BoundingBox chunkBounds, ChunkPos chunk, BlockPos pivot) {
        int floor = house.minY();
        for (int x = Math.max(house.minX(), chunkBounds.minX()); x <= Math.min(house.maxX(), chunkBounds.maxX()); x++) {
            for (int z = Math.max(house.minZ(), chunkBounds.minZ()); z <= Math.min(house.maxZ(), chunkBounds.maxZ()); z++) {
                BlockPos base = new BlockPos(x, floor, z);
                grade(level, base, false);
                underpin(level, base);
            }
        }
        Direction side = front.getClockWise();
        for (int distance = 1; distance <= APPROACH_LENGTH; distance++) {
            BlockPos step = door.relative(front, distance);
            int grade = Math.min(3, distance - 1);
            for (int width = -1; width <= 1; width++) {
                BlockPos column = step.relative(side, width);
                if (chunkBounds.isInside(column)) {
                    int natural = ground(level, column);
                    if (natural != Integer.MIN_VALUE) {
                        int y = Math.clamp(natural, floor - grade, floor + grade);
                        grade(level, column.atY(y), true);
                    }
                }
            }
        }
    }

    private static void underpin(WorldGenLevel level, BlockPos floor) {
        for (int depth = 1; depth <= 6; depth++) {
            BlockPos pos = floor.below(depth);
            BlockState state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty() || (!state.canBeReplaced() && !state.isFaceSturdy(level, pos, Direction.UP))) {
                return;
            }
            if (state.isFaceSturdy(level, pos, Direction.UP)) {
                for (int gap = 1; gap < depth; gap++) {
                    level.setBlock(floor.below(gap), Blocks.COBBLESTONE.defaultBlockState(), 2);
                }
                return;
            }
        }
    }

    private static int ground(WorldGenLevel level, BlockPos column) {
        for (int dy = 3; dy >= -5; dy--) {
            BlockPos pos = column.offset(0, dy, 0);
            BlockState state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty()) {
                return Integer.MIN_VALUE;
            }
            if (state.isFaceSturdy(level, pos, Direction.UP)) {
                return pos.getY();
            }
        }
        return Integer.MIN_VALUE;
    }

    private static void grade(WorldGenLevel level, BlockPos top, boolean path) {
        int surface = ground(level, top);
        if (surface == Integer.MIN_VALUE || surface > top.getY() + 2 || surface < top.getY() - 4) {
            return;
        }
        for (int y = top.getY() + 1; y <= Math.max(surface, top.getY() + 2); y++) {
            BlockPos pos = top.atY(y);
            BlockState state = level.getBlockState(pos);
            if (!state.isAir() && (state.is(BlockTags.DIRT) || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.canBeReplaced())) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            }
        }
        for (int y = surface + 1; y <= top.getY(); y++) {
            level.setBlock(top.atY(y), (path ? Blocks.DIRT : Blocks.COBBLESTONE).defaultBlockState(), 2);
        }
        BlockState cap = level.getBlockState(top);
        if (path && (cap.is(BlockTags.DIRT) || cap.is(BlockTags.BASE_STONE_OVERWORLD))) {
            level.setBlock(top, Blocks.DIRT_PATH.defaultBlockState(), 2);
        }
    }
}
