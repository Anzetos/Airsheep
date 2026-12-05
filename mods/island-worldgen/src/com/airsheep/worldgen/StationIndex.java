package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.event.level.ChunkEvent;

final class StationIndex extends SavedData {
    private static final Factory<StationIndex> FACTORY = new Factory<>(StationIndex::new, StationIndex::read, null);

    private final Map<Long, BlockPos> centers = new LinkedHashMap<>();
    private final Map<IslandMapTile, Map<Long, BlockPos>> tiles = new HashMap<>();

    private boolean record(long chunk, BlockPos center) {
        BlockPos previous = centers.put(chunk, center);
        if (center.equals(previous)) {
            return false;
        }
        var tile = IslandMapTile.at(center.getX(), center.getZ());
        if (previous != null) {
            var oldTile = IslandMapTile.at(previous.getX(), previous.getZ());
            if (!oldTile.equals(tile)) {
                var entries = tiles.get(oldTile);
                entries.remove(chunk);
                if (entries.isEmpty()) {
                    tiles.remove(oldTile);
                }
            }
        }
        tiles.computeIfAbsent(tile, ignored -> new LinkedHashMap<>()).put(chunk, center);
        return true;
    }

    private static StationIndex read(CompoundTag tag, HolderLookup.Provider registries) {
        var index = new StationIndex();
        for (Tag entry : tag.getList("villages", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) entry;
            NbtUtils.readBlockPos(row, "position").ifPresent(pos -> index.record(row.getLong("chunk"), pos));
        }
        return index;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var list = new ListTag();
        centers.forEach((key, pos) -> {
            var row = new CompoundTag();
            row.putLong("chunk", key);
            row.put("position", NbtUtils.writeBlockPos(pos));
            list.add(row);
        });
        tag.put("villages", list);
        return tag;
    }

    static void onChunk(ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getChunk() instanceof LevelChunk chunk)
            || !IslandSpawn.isIslandWorld(level)) {
            return;
        }
        var structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(StationAtlas.VILLAGE);
        var start = structure == null ? null : chunk.getStartForStructure(structure);
        if (start == null || !start.isValid()) {
            return;
        }
        BlockPos center = start.getBoundingBox().getCenter();
        long key = chunk.getPos().toLong();
        level.getServer().executeIfPossible(() -> {
            var index = get(level);
            if (index.record(key, center)) {
                index.setDirty();
            }
        });
    }

    static List<IslandChart.Node> inTile(ServerLevel level, IslandMapTile tile) {
        List<IslandChart.Node> out = new ArrayList<>();
        get(level).tiles.getOrDefault(tile, Map.of()).forEach((chunk, pos) -> {
            IslandBand band = IslandBand.at(pos.getY());
            if (band != IslandBand.GROUND) {
                out.add(new IslandChart.Node(pos, band, IslandChart.Kind.STATION, 1, false, chunk));
            }
        });
        return out;
    }

    static Map<Long, BlockPos> aroundTile(ServerLevel level, IslandMapTile tile) {
        var index = get(level);
        Map<Long, BlockPos> result = new HashMap<>();
        for (int z = tile.z() - 1; z <= tile.z() + 1; z++) {
            for (int x = tile.x() - 1; x <= tile.x() + 1; x++) {
                result.putAll(index.tiles.getOrDefault(new IslandMapTile(x, z), Map.of()));
            }
        }
        return result;
    }

    private static StationIndex get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, "airsheep_village_stations");
    }
}
