package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;

import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

final class IslandMapNetwork {
    private static final int[] WIDTHS = {2048, 4096, 8192, 8192, 16384};
    static final int DEBUG_RANGE = 3;
    private static final int MAX_NODES = 4096;
    private static final int SEARCH_DISTANCE = IslandMapTile.MAX_PAN + 8192 + IslandMapTile.ROUTE_MARGIN + IslandMapTile.SIZE;
    private static final Semaphore TERRAIN_JOBS = new Semaphore(2);
    private static final Semaphore STATION_JOBS = new Semaphore(2);
    private static final Set<Work> ACTIVE = ConcurrentHashMap.newKeySet();

    enum Part { TERRAIN, STATIONS, KNOWN }
    enum Result { READY, BUSY, FAILED }

    private record Work(ServerPlayer player, Part part) {}

    private IslandMapNetwork() {}

    static int width(int range) {
        return WIDTHS[range];
    }

    static int nextRange(int range) {
        return debug(range) ? DEBUG_RANGE + (range - DEBUG_RANGE + 1) % (WIDTHS.length - DEBUG_RANGE)
            : (range + 1) % DEBUG_RANGE;
    }

    static boolean debug(int range) {
        return range >= DEBUG_RANGE;
    }

    static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("5");
        registrar.playToServer(Request.TYPE, Request.CODEC, (request, context) -> {
            if (context.player() instanceof ServerPlayer player) {
                context.enqueueWork(() -> prepare(player, request));
            }
        });
        registrar.playToClient(Reply.TYPE, Reply.CODEC, (reply, context) ->
            context.enqueueWork(() -> IslandMapClient.receive(reply)));
    }

    private static void prepare(ServerPlayer player, Request request) {
        var level = player.serverLevel();
        var server = level.getServer();
        var tile = request.tile;
        long centerX = tile.centerX();
        long centerZ = tile.centerZ();
        if (!IslandSpawn.isIslandWorld(level)
            || (request.part == Part.STATIONS && !server.isSingleplayer() && !player.hasPermissions(2))
            || Math.abs(centerX - player.getBlockX()) > SEARCH_DISTANCE
            || Math.abs(centerZ - player.getBlockZ()) > SEARCH_DISTANCE) {
            PacketDistributor.sendToPlayer(player, new Reply(request.id, Result.FAILED, List.of()));
            return;
        }
        int x = (int) centerX;
        int z = (int) centerZ;
        if (request.part == Part.KNOWN) {
            PacketDistributor.sendToPlayer(player, new Reply(request.id, Result.READY, StationIndex.inTile(level, tile)));
            return;
        }

        var work = new Work(player, request.part);
        Semaphore jobs = request.part == Part.TERRAIN ? TERRAIN_JOBS : STATION_JOBS;
        if (!ACTIVE.add(work)) {
            PacketDistributor.sendToPlayer(player, new Reply(request.id, Result.BUSY, List.of()));
            return;
        }
        if (!jobs.tryAcquire()) {
            ACTIVE.remove(work);
            PacketDistributor.sendToPlayer(player, new Reply(request.id, Result.BUSY, List.of()));
            return;
        }
        var exterior = level.getChunkSource().randomState().router().initialDensityWithoutJaggedness();
        var indexed = request.part == Part.STATIONS ? StationIndex.aroundTile(level, tile) : Map.<Long, BlockPos>of();
        CompletableFuture.supplyAsync(() -> {
            if (request.part == Part.TERRAIN) {
                return sampleTile(exterior, tile);
            }
            try {
                return StationAtlas.stations(level, indexed, x, z, IslandMapTile.SIZE).stream()
                    .filter(node -> tile.contains(node.position())).toList();
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }, Util.backgroundExecutor()).whenComplete((nodes, error) -> {
            ACTIVE.remove(work);
            jobs.release();
            server.execute(() -> {
                if (error != null) {
                    LogUtils.getLogger().warn("Could not sample Airsheep chart tile {}", tile, error);
                }
                if (player.connection == null || !player.connection.isAcceptingMessages() || player.serverLevel() != level) {
                    return;
                }
                var result = new ArrayList<IslandChart.Node>();
                if (error == null) {
                    var current = StationIndex.inTile(level, tile);
                    Set<Long> observed = new HashSet<>();
                    for (var station : current) {
                        observed.add(station.stationChunk());
                    }
                    result.addAll(current);
                    nodes.stream().filter(node -> !node.kind().isStation() || !observed.contains(node.stationChunk()))
                        .forEach(result::add);
                }
                boolean success = error == null && result.size() <= MAX_NODES;
                PacketDistributor.sendToPlayer(player, new Reply(request.id, success ? Result.READY : Result.FAILED,
                    success ? List.copyOf(result) : List.of()));
            });
        });
    }

    static List<IslandChart.Node> sampleTile(DensityFunction density, IslandMapTile tile) {
        IslandCells[] cells = new IslandCells[1];
        density.mapAll(function -> {
            if (function instanceof IslandCells layout) {
                cells[0] = layout;
            }
            return function;
        });
        if (cells[0] == null) {
            throw new IllegalStateException("Airsheep island cells are missing from the density router");
        }
        int x = (int) tile.centerX();
        int z = (int) tile.centerZ();
        int radius = IslandMapTile.SIZE / 2;
        int west = Math.floorDiv(x - radius, IslandCells.CELL) - 1;
        int east = Math.floorDiv(x + radius, IslandCells.CELL) + 1;
        int north = Math.floorDiv(z - radius, IslandCells.CELL) - 1;
        int south = Math.floorDiv(z + radius, IslandCells.CELL) + 1;
        List<IslandChart.Node> nodes = new ArrayList<>();
        for (int cz = north; cz <= south; cz++) {
            for (int cx = west; cx <= east; cx++) {
                IslandCells.Footprint cell = cells[0].footprint(cx, cz);
                if (cell == null) {
                    continue;
                }
                List<BlockPos> anchors = cell.centers().stream()
                    .map(center -> terrainAnchor(density, cell.band(), center)).filter(java.util.Objects::nonNull).toList();
                if (anchors.isEmpty()) {
                    continue;
                }
                BlockPos pos = anchors.getFirst();
                if (!tile.contains(pos)) {
                    continue;
                }
                var kind = cell.large() ? IslandChart.Kind.LARGE
                    : anchors.size() > 1 ? IslandChart.Kind.GROUP : IslandChart.Kind.SINGLE;
                nodes.add(withSurface(density, new IslandChart.Node(pos, cell.band(), kind, anchors.size(), false)));
            }
        }
        return List.copyOf(nodes);
    }

    private static BlockPos terrainAnchor(DensityFunction density, IslandBand band, IslandCells.Center center) {
        for (int radius = 0; radius <= 32; radius += 8) {
            for (int dz = -radius; dz <= radius; dz += 8) {
                for (int dx = -radius; dx <= radius; dx += 8) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int x = center.x() + dx;
                    int z = center.z() + dz;
                    int y = occupiedY(density, band, x, z);
                    if (y != Integer.MIN_VALUE) {
                        return new BlockPos(x, y, z);
                    }
                }
            }
        }
        return null;
    }

    private static int occupiedY(DensityFunction density, IslandBand band, int x, int z) {
        // Native relief can put the surface below the band's nominal altitude,
        // while some small islands exist only near the top of their taper.
        for (int y = band.center() - 4; y >= band.terrainSampleY(); y -= 7) {
            if (solid(density, x, y, z)) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static IslandChart.Node withSurface(DensityFunction density, IslandChart.Node node) {
        BlockPos pos = node.position();
        int low = pos.getY();
        int high = node.band().center() + IslandBand.MAX_SURFACE_OFFSET + 1;
        while (high - low > 1) {
            int mid = (low + high) >> 1;
            if (solid(density, pos.getX(), mid, pos.getZ())) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return new IslandChart.Node(pos.atY(Math.min(high, node.band().center() + IslandBand.MAX_SURFACE_OFFSET)),
            node.band(), node.kind(), node.members(), node.partial());
    }

    private static boolean solid(DensityFunction density, int x, int y, int z) {
        return density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0;
    }

    record Request(int id, IslandMapTile tile, Part part) implements CustomPacketPayload {
        static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("island_test", "chart_request"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
            (buf, message) -> {
                buf.writeVarInt(message.id);
                buf.writeInt(message.tile.x());
                buf.writeInt(message.tile.z());
                buf.writeEnum(message.part);
            }, buf -> new Request(buf.readVarInt(), new IslandMapTile(buf.readInt(), buf.readInt()), buf.readEnum(Part.class)));

        @Override
        public Type<Request> type() {
            return TYPE;
        }
    }

    record Reply(int id, Result result, List<IslandChart.Node> nodes) implements CustomPacketPayload {
        static final Type<Reply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("island_test", "chart_reply"));
        static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of(
            (buf, message) -> {
                buf.writeVarInt(message.id);
                buf.writeEnum(message.result);
                buf.writeVarInt(message.nodes.size());
                for (var node : message.nodes) {
                    buf.writeBlockPos(node.position());
                    buf.writeEnum(node.band());
                    buf.writeEnum(node.kind());
                    buf.writeVarInt(node.members());
                    buf.writeBoolean(node.partial());
                    if (node.kind().isStation()) {
                        buf.writeLong(node.stationChunk());
                    }
                }
            }, buf -> {
                int id = buf.readVarInt();
                Result result = buf.readEnum(Result.class);
                int size = buf.readVarInt();
                if (size < 0 || size > MAX_NODES) {
                    throw new IllegalArgumentException("Invalid island chart size");
                }
                List<IslandChart.Node> nodes = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    BlockPos pos = buf.readBlockPos();
                    IslandBand band = buf.readEnum(IslandBand.class);
                    IslandChart.Kind kind = buf.readEnum(IslandChart.Kind.class);
                    int members = buf.readVarInt();
                    boolean partial = buf.readBoolean();
                    nodes.add(new IslandChart.Node(pos, band, kind, members, partial, kind.isStation() ? buf.readLong() : 0));
                }
                return new Reply(id, result, List.copyOf(nodes));
            });

        @Override
        public Type<Reply> type() {
            return TYPE;
        }
    }
}
