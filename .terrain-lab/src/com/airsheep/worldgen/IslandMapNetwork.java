package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
    private static final int DEBUG_PADDING = 3072;
    private static final int[] STEPS = {16, 24, 40};
    private static final int MAX_NODES = 32768;
    private static final int MAX_CENTER_DISTANCE = 16384;
    private static final Semaphore JOBS = new Semaphore(2);
    // Accessed only on the server thread.
    private static final Set<UUID> ACTIVE = new HashSet<>();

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
        var registrar = event.registrar("3");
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
        UUID id = player.getUUID();
        if (!IslandSpawn.isIslandWorld(level)
            || request.range < 0 || request.range >= WIDTHS.length
            || (debug(request.range) && !server.isSingleplayer() && !player.hasPermissions(2))
            || Math.abs((long) request.x - player.getBlockX()) > MAX_CENTER_DISTANCE
            || Math.abs((long) request.z - player.getBlockZ()) > MAX_CENTER_DISTANCE) {
            PacketDistributor.sendToPlayer(player, new Reply(request.id, false, List.of()));
            return;
        }
        if (!request.terrain) {
            var stations = StationIndex.inRegion(level, request.x, request.z, width(request.range));
            PacketDistributor.sendToPlayer(player, new Reply(request.id, stations.size() <= MAX_NODES,
                stations.size() <= MAX_NODES ? stations : List.of()));
            return;
        }
        if (ACTIVE.contains(id) || !JOBS.tryAcquire()) {
            PacketDistributor.sendToPlayer(player, new Reply(request.id, false, List.of()));
            return;
        }
        ACTIVE.add(id);
        DensityFunction density = level.getChunkSource().randomState().router().finalDensity();
        // Sample the immutable seed noise off the server thread. This does not ask for chunks.
        CompletableFuture.supplyAsync(() -> sample(density, request.x, request.z, request.range), Util.backgroundExecutor())
            .whenComplete((nodes, error) -> {
                JOBS.release();
                server.execute(() -> {
                    ACTIVE.remove(id);
                    if (error != null) {
                        LogUtils.getLogger().warn("Could not sample Airsheep regional chart", error);
                    }
                    if (player.connection != null && player.connection.isAcceptingMessages()
                        && player.serverLevel() == level) {
                        List<IslandChart.Node> result = new ArrayList<>();
                        if (error == null) {
                            result.addAll(StationIndex.inRegion(level, request.x, request.z, width(request.range)));
                            result.addAll(nodes);
                        }
                        boolean complete = error == null && result.size() <= MAX_NODES;
                        PacketDistributor.sendToPlayer(player, new Reply(request.id, complete,
                            complete ? List.copyOf(result) : List.of()));
                    }
                });
            });
    }

    static List<IslandChart.Node> sample(DensityFunction density, int x, int z, int range) {
        if (debug(range)) {
            return debugSample(density, x, z, width(range));
        }
        int span = WIDTHS[range];
        int step = STEPS[range];
        int left = x - span / 2;
        int north = z - span / 2;
        int right = left + span;
        int south = north + span;
        List<IslandChart.Sample> samples = new ArrayList<>();
        IslandBand[] bands = IslandBand.spawnOrder();
        for (int wz = Math.ceilDiv(north, step) * step; wz < south; wz += step) {
            for (int wx = Math.ceilDiv(left, step) * step; wx < right; wx += step) {
                for (IslandBand band : bands) {
                    int base = scanY(band);
                    if (!solid(density, wx, base, wz)) {
                        continue;
                    }
                    samples.add(new IslandChart.Sample(new BlockPos(wx, base, wz), band, true));
                    break; // Island bands use disjoint horizontal ownership.
                }
            }
        }
        List<IslandChart.Node> nodes = IslandChart.nodes(samples, step,
            (wx, wz) -> wx >= left && wx < right && wz >= north && wz < south,
            (first, second) -> {
                int mx = (first.position().getX() + second.position().getX()) >> 1;
                int mz = (first.position().getZ() + second.position().getZ()) >> 1;
                return solid(density, mx, scanY(first.band()), mz);
            });
        // A regional node only needs the altitude of its representative column.
        return nodes.stream().map(node -> withSurface(density, node)).toList();
    }

    private static List<IslandChart.Node> debugSample(DensityFunction density, int x, int z, int width) {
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
        int radius = width / 2 + DEBUG_PADDING;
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
                if (Math.abs(pos.getX() - x) > radius || Math.abs(pos.getZ() - z) > radius) {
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
        int y = scanY(band);
        for (int radius = 0; radius <= 32; radius += 8) {
            for (int dz = -radius; dz <= radius; dz += 8) {
                for (int dx = -radius; dx <= radius; dx += 8) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int x = center.x() + dx;
                    int z = center.z() + dz;
                    if (solid(density, x, y, z)) {
                        return new BlockPos(x, y, z);
                    }
                }
            }
        }
        return null;
    }

    private static int scanY(IslandBand band) {
        return band.center() - 3;
    }

    private static IslandChart.Node withSurface(DensityFunction density, IslandChart.Node node) {
        BlockPos pos = node.position();
        int low = pos.getY();
        int high = node.band().center() + 101;
        while (high - low > 1) {
            int mid = (low + high) >> 1;
            if (solid(density, pos.getX(), mid, pos.getZ())) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return new IslandChart.Node(pos.atY(Math.min(high, node.band().center() + 100)),
            node.band(), node.kind(), node.members(), node.partial());
    }

    private static boolean solid(DensityFunction density, int x, int y, int z) {
        return density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0;
    }

    record Request(int id, int x, int z, int range, boolean terrain) implements CustomPacketPayload {
        static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("island_test", "chart_request"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
            (buf, message) -> {
                buf.writeVarInt(message.id);
                buf.writeInt(message.x);
                buf.writeInt(message.z);
                buf.writeByte(message.range);
                buf.writeBoolean(message.terrain);
            }, buf -> new Request(buf.readVarInt(), buf.readInt(), buf.readInt(), buf.readUnsignedByte(), buf.readBoolean()));

        @Override
        public Type<Request> type() {
            return TYPE;
        }
    }

    record Reply(int id, boolean available, List<IslandChart.Node> nodes) implements CustomPacketPayload {
        static final Type<Reply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("island_test", "chart_reply"));
        static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of(
            (buf, message) -> {
                buf.writeVarInt(message.id);
                buf.writeBoolean(message.available);
                buf.writeVarInt(message.nodes.size());
                for (var node : message.nodes) {
                    buf.writeBlockPos(node.position());
                    buf.writeEnum(node.band());
                    buf.writeEnum(node.kind());
                    buf.writeVarInt(node.members());
                    buf.writeBoolean(node.partial());
                }
            }, buf -> {
                int id = buf.readVarInt();
                boolean available = buf.readBoolean();
                int size = buf.readVarInt();
                if (size < 0 || size > MAX_NODES) {
                    throw new IllegalArgumentException("Invalid island chart size");
                }
                List<IslandChart.Node> nodes = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    nodes.add(new IslandChart.Node(buf.readBlockPos(), buf.readEnum(IslandBand.class),
                        buf.readEnum(IslandChart.Kind.class), buf.readVarInt(), buf.readBoolean()));
                }
                return new Reply(id, available, List.copyOf(nodes));
            });

        @Override
        public Type<Reply> type() {
            return TYPE;
        }
    }
}
