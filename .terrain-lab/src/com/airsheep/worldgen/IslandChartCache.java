package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.neoforged.neoforge.network.PacketDistributor;

final class IslandChartCache {
    record Region(int x, int z, int range) {
        static Region around(BlockPos pos, int range) {
            int stride = IslandMapNetwork.width(range) / 2;
            return new Region(Math.floorDiv(pos.getX() + stride / 2, stride) * stride,
                Math.floorDiv(pos.getZ() + stride / 2, stride) * stride, range);
        }
    }

    private record Query(Region region, boolean terrain, long expires) {}

    private static final int MAX_REGIONS = 24;
    private static final Map<Region, List<IslandChart.Node>> charts = new LinkedHashMap<>(32, .75f, true);
    private static final Map<Integer, Query> pending = new HashMap<>();
    private static ClientLevel world;
    private static int nextId;

    private IslandChartCache() {}

    static List<IslandChart.Node> cached(Region region) {
        syncWorld();
        return charts.get(region);
    }

    static void request(Region region, boolean terrain) {
        syncWorld();
        long now = System.nanoTime();
        pending.values().removeIf(query -> query.expires < now);
        if (pending.values().stream().anyMatch(query -> query.region.equals(region))) {
            return;
        }
        int id = ++nextId;
        pending.put(id, new Query(region, terrain, now + 19_000_000_000L));
        PacketDistributor.sendToServer(new IslandMapNetwork.Request(id, region.x, region.z, region.range, terrain));
    }

    static void receive(IslandMapNetwork.Reply reply) {
        syncWorld();
        Query query = pending.remove(reply.id());
        if (query == null) {
            return;
        }
        if (reply.available()) {
            List<IslandChart.Node> result = new ArrayList<>();
            if (!query.terrain) {
                result.addAll(charts.getOrDefault(query.region, List.of()).stream()
                    .filter(node -> node.kind() != IslandChart.Kind.STATION).toList());
            }
            result.addAll(reply.nodes());
            charts.put(query.region, List.copyOf(result));
            while (charts.size() > MAX_REGIONS) {
                charts.remove(charts.keySet().iterator().next());
            }
        }
        if (Minecraft.getInstance().screen instanceof IslandMapScreen screen) {
            screen.receive(query.region, reply.available(), charts.get(query.region));
        }
    }

    private static void syncWorld() {
        ClientLevel current = Minecraft.getInstance().level;
        if (world != current) {
            world = current;
            charts.clear();
            pending.clear();
        }
    }
}
