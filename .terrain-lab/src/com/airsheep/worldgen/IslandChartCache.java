package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.neoforge.network.PacketDistributor;

final class IslandChartCache {
    private static final int MAX_TILES = 512;
    private static final long SECOND = 1_000_000_000L;
    private static final long KNOWN_INTERVAL = 30 * SECOND;
    private static final Map<IslandMapTile, TileData> TILES = new LinkedHashMap<>(128, .75f, true);
    private static final Map<IslandMapNetwork.Part, Query> PENDING = new EnumMap<>(IslandMapNetwork.Part.class);
    private static ClientLevel world;
    private static int nextId;
    private static int revision;

    private static final class TileData {
        List<IslandChart.Node> terrain;
        List<IslandChart.Node> predictions;
        List<IslandChart.Node> known = List.of();
        long knownRead;
        final Map<IslandMapNetwork.Part, Long> retry = new EnumMap<>(IslandMapNetwork.Part.class);
    }

    private record Query(int id, IslandMapTile tile, long expires) {}

    record View(List<IslandChart.Node> terrain, List<IslandChart.Node> stations, int terrainReady, int stationReady) {}

    private IslandChartCache() {}

    static int revision() {
        syncWorld();
        return revision;
    }

    static View view(List<IslandMapTile> display, List<IslandMapTile> terrainTiles, boolean debug) {
        syncWorld();
        var terrain = new ArrayList<IslandChart.Node>();
        var stations = new LinkedHashMap<Long, IslandChart.Node>();
        int terrainReady = 0;
        int stationReady = 0;
        for (var tile : terrainTiles) {
            var data = TILES.get(tile);
            if (data != null && data.terrain != null) {
                terrain.addAll(data.terrain);
            }
        }
        for (var tile : display) {
            var data = TILES.get(tile);
            if (data == null) {
                continue;
            }
            if (data.terrain != null) {
                terrainReady++;
            }
            if (debug && data.predictions != null) {
                stationReady++;
                for (var node : data.predictions) {
                    stations.merge(node.stationChunk(), node, IslandChartCache::preferKnown);
                }
            }
            for (var node : data.known) {
                stations.merge(node.stationChunk(), node, IslandChartCache::preferKnown);
            }
        }
        return new View(List.copyOf(terrain), List.copyOf(stations.values()), terrainReady, stationReady);
    }

    private static IslandChart.Node preferKnown(IslandChart.Node first, IslandChart.Node second) {
        return first.kind() == IslandChart.Kind.STATION ? first : second;
    }

    static void request(List<IslandMapTile> terrain, List<IslandMapTile> display, boolean debug) {
        syncWorld();
        if (world == null || Minecraft.getInstance().getConnection() == null) {
            return;
        }
        long now = System.nanoTime();
        for (var it = PENDING.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            if (now > entry.getValue().expires) {
                data(entry.getValue().tile).retry.put(entry.getKey(), now + SECOND);
                it.remove();
            }
        }
        enqueue(IslandMapNetwork.Part.TERRAIN, terrain, now);
        if (debug) {
            enqueue(IslandMapNetwork.Part.STATIONS, display, now);
        }
        enqueue(IslandMapNetwork.Part.KNOWN, display, now);
    }

    private static void enqueue(IslandMapNetwork.Part part, List<IslandMapTile> priority, long now) {
        if (PENDING.containsKey(part)) {
            return;
        }
        for (var tile : priority) {
            TileData cached = TILES.get(tile);
            if (cached != null && now < cached.retry.getOrDefault(part, 0L)) {
                continue;
            }
            boolean needed = switch (part) {
                case TERRAIN -> cached == null || cached.terrain == null;
                case STATIONS -> cached != null && cached.terrain != null && cached.predictions == null;
                case KNOWN -> cached != null && cached.terrain != null && now - cached.knownRead >= KNOWN_INTERVAL;
            };
            if (!needed) {
                continue;
            }
            int id = ++nextId;
            long timeout = part == IslandMapNetwork.Part.STATIONS ? 120 * SECOND : 20 * SECOND;
            PENDING.put(part, new Query(id, tile, now + timeout));
            PacketDistributor.sendToServer(new IslandMapNetwork.Request(id, tile, part));
            return;
        }
    }

    static void receive(IslandMapNetwork.Reply reply) {
        syncWorld();
        var match = PENDING.entrySet().stream().filter(entry -> entry.getValue().id == reply.id()).findFirst();
        if (match.isEmpty()) {
            return;
        }
        var part = match.orElseThrow().getKey();
        var tile = PENDING.remove(part).tile;
        var entry = data(tile);
        long now = System.nanoTime();
        if (reply.result() != IslandMapNetwork.Result.READY) {
            entry.retry.put(part, now + (reply.result() == IslandMapNetwork.Result.BUSY ? SECOND : 15 * SECOND));
            return;
        }
        entry.retry.remove(part);
        switch (part) {
            case TERRAIN -> {
                entry.terrain = reply.nodes().stream().filter(node -> !node.kind().isStation()).toList();
                entry.known = reply.nodes().stream().filter(node -> node.kind() == IslandChart.Kind.STATION).toList();
                entry.knownRead = now;
                revision++;
            }
            case STATIONS -> {
                entry.predictions = reply.nodes();
                revision++;
            }
            case KNOWN -> {
                if (!entry.known.equals(reply.nodes())) {
                    entry.known = reply.nodes();
                    revision++;
                }
                entry.knownRead = now;
            }
        }
    }

    private static TileData data(IslandMapTile tile) {
        var result = TILES.computeIfAbsent(tile, ignored -> new TileData());
        while (TILES.size() > MAX_TILES) {
            TILES.remove(TILES.keySet().iterator().next());
        }
        return result;
    }

    private static void syncWorld() {
        ClientLevel current = Minecraft.getInstance().level;
        if (world != current) {
            world = current;
            TILES.clear();
            PENDING.clear();
            revision++;
        }
    }
}
