package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.WorldGenRegion;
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

/** The planned local earthworks for one house. Older structures retain their original lot piece. */
final class StationGrading extends StructurePiece {
    static DeferredHolder<StructurePieceType, StructurePieceType> TYPE;

    enum Finish { FOUNDATION, VERGE, PATH, LANDING }

    record Column(BlockPos surface, Finish finish) {}

    private final List<Column> columns;

    StationGrading(BoundingBox bounds, List<Column> columns) {
        super(TYPE.get(), 0, bounds);
        this.columns = List.copyOf(columns);
    }

    StationGrading(CompoundTag tag) {
        super(TYPE.get(), tag);
        var saved = new ArrayList<Column>();
        for (Tag entry : tag.getList("columns", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) entry;
            saved.add(new Column(BlockPos.of(row.getLong("pos")), Finish.values()[row.getByte("finish")]));
        }
        columns = List.copyOf(saved);
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        var rows = new net.minecraft.nbt.ListTag();
        for (Column column : columns) {
            var row = new CompoundTag();
            row.putLong("pos", column.surface.asLong());
            row.putByte("finish", (byte) column.finish.ordinal());
            rows.add(row);
        }
        tag.put("columns", rows);
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                            RandomSource random, BoundingBox chunkBounds, ChunkPos chunk, BlockPos pivot) {
        for (Column column : columns) {
            if (chunkBounds.isInside(column.surface)) {
                grade(level, column);
            }
        }
    }

    static boolean finishPaths(WorldGenLevel level, ChunkPos chunk) {
        if (!(level instanceof WorldGenRegion region)) {
            return false;
        }
        boolean changed = false;
        for (var start : StationVillage.startsIn(region, chunk)) {
            for (var piece : start.getPieces()) {
                if (!(piece instanceof StationGrading plot)) {
                    continue;
                }
                for (var column : plot.columns) {
                    BlockPos surface = column.surface;
                    if ((surface.getX() >> 4) != chunk.x || (surface.getZ() >> 4) != chunk.z) {
                        continue;
                    }
                    BlockState state = level.getBlockState(surface);
                    boolean road = column.finish == Finish.PATH && state.is(Blocks.DIRT_PATH);
                    boolean landing = column.finish == Finish.LANDING && state.getFluidState().isEmpty()
                        && (state.is(Blocks.DIRT_PATH) || state.isFaceSturdy(level, surface, Direction.UP));
                    if (!road && !landing) {
                        continue;
                    }
                    for (int dy = 1; dy <= 2; dy++) {
                        BlockPos pos = surface.above(dy);
                        BlockState obstruction = level.getBlockState(pos);
                        if (obstruction.is(BlockTags.LEAVES) || obstruction.is(Blocks.SNOW)) {
                            changed |= level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                        }
                    }
                }
            }
        }
        return changed;
    }

    private static void grade(WorldGenLevel level, Column column) {
        BlockPos top = column.surface;
        if (column.finish == Finish.LANDING) {
            // Preserve the naturally supported apron outside the template stair.
            if (naturalSurface(level, top) == top.getY()) {
                BlockState ground = level.getBlockState(top);
                if (ground.is(BlockTags.DIRT) || ground.is(BlockTags.BASE_STONE_OVERWORLD)) {
                    level.setBlock(top, Blocks.DIRT_PATH.defaultBlockState(), 2);
                }
            }
            return;
        }
        int surfaceY = naturalSurface(level, top);
        if (surfaceY == Integer.MIN_VALUE || (column.finish == Finish.VERGE && surfaceY < top.getY())) {
            return;
        }
        for (int dy = 1; dy <= 2; dy++) {
            BlockPos pos = top.above(dy);
            BlockState state = level.getBlockState(pos);
            if (state.is(BlockTags.DIRT) || state.is(BlockTags.BASE_STONE_OVERWORLD)) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            }
        }
        for (int y = surfaceY + 1; y <= top.getY(); y++) {
            level.setBlock(top.atY(y),
                (column.finish == Finish.FOUNDATION
                    ? Blocks.COBBLESTONE : Blocks.DIRT).defaultBlockState(), 2);
        }
        if (column.finish == Finish.FOUNDATION) {
            BlockPos below = top.below();
            // A one-block rock shelf can still have a small void directly below it.
            if (level.isEmptyBlock(below) && level.getBlockState(below.below()).isFaceSturdy(level, below.below(), Direction.UP)) {
                level.setBlock(below, Blocks.COBBLESTONE.defaultBlockState(), 2);
            }
        }
        BlockState cap = level.getBlockState(top);
        if (column.finish == Finish.PATH && (cap.is(BlockTags.DIRT) || cap.is(BlockTags.BASE_STONE_OVERWORLD))) {
            level.setBlock(top, Blocks.DIRT_PATH.defaultBlockState(), 2);
        }
    }

    private static int naturalSurface(WorldGenLevel level, BlockPos top) {
        // Never tunnel into a steep wall or build a tall column when interpolation differs from the plan.
        for (int dy = 3; dy >= -3; dy--) {
            BlockPos pos = top.offset(0, dy, 0);
            BlockState state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty()) {
                return Integer.MIN_VALUE;
            }
            if (state.isFaceSturdy(level, pos, Direction.UP)) {
                return dy == 3 || dy == -3 ? Integer.MIN_VALUE : pos.getY();
            }
        }
        return Integer.MIN_VALUE;
    }
}
