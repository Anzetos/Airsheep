package com.airsheep.worldgen;

import java.util.ArrayList;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.event.level.ChunkEvent;

final class StationIndex extends SavedData {
    private static final ResourceLocation STATION = ResourceLocation.fromNamespaceAndPath("island_test", "station_village");
    private static final Factory<StationIndex> FACTORY = new Factory<>(StationIndex::new, StationIndex::read, null);

    private final Map<Long, BlockPos> centers = new LinkedHashMap<>();

    private static StationIndex read(CompoundTag tag, HolderLookup.Provider registries) {
        var index = new StationIndex();
        for (Tag entry : tag.getList("villages", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) entry;
            NbtUtils.readBlockPos(row, "position").ifPresent(pos -> index.centers.put(row.getLong("chunk"), pos));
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
        var structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(STATION);
        var start = structure == null ? null : chunk.getStartForStructure(structure);
        if (start == null || !start.isValid()) {
            return;
        }
        BlockPos center = start.getBoundingBox().getCenter();
        long key = chunk.getPos().toLong();
        level.getServer().executeIfPossible(() -> {
            var index = get(level);
            if (!center.equals(index.centers.put(key, center))) {
                index.setDirty();
            }
        });
    }

    static List<IslandChart.Node> inRegion(ServerLevel level, int x, int z, int width) {
        int radius = width / 2;
        List<IslandChart.Node> out = new ArrayList<>();
        for (BlockPos pos : get(level).centers.values()) {
            if (Math.abs(pos.getX() - x) <= radius && Math.abs(pos.getZ() - z) <= radius) {
                IslandBand band = IslandBand.at(pos.getY());
                if (band != IslandBand.GROUND) {
                    out.add(new IslandChart.Node(pos, band, IslandChart.Kind.STATION, 1, false));
                }
            }
        }
        return out;
    }

    private static StationIndex get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, "airsheep_village_stations");
    }
}
