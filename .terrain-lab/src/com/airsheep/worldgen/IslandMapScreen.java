package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import org.lwjgl.glfw.GLFW;

final class IslandMapScreen extends Screen {
    private static final int CHUNK_RADIUS = 12;
    private static final int MAP_TOP = 51;
    private static final int MAP_BOTTOM = 63;
    private static final int GUIDE_RADIUS = CHUNK_RADIUS * 16;
    private static final IslandBand[] BANDS = {
        IslandBand.LOW, IslandBand.MIDDLE, IslandBand.HIGH, IslandBand.EXTREME
    };
    private static final int PLAYER_COLOR = 0xff65edff;
    private static final int SELECTED_COLOR = 0xffffce83;

    private List<IslandChart.Node> nodes = List.of();
    private final List<IslandChart.Node> visible = new ArrayList<>();
    private BlockPos center;
    private IslandChart.Node target;
    private float yaw = .62f;
    private float zoom = 1;
    private int bandIndex;
    private boolean dragged;

    IslandMapScreen() {
        super(Component.translatable("screen.island_test.map"));
    }

    @Override
    protected void init() {
        if (center == null) {
            refresh();
        }
    }

    private void refresh() {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }
        center = minecraft.player.blockPosition();
        target = null;
        var samples = new ArrayList<IslandChart.Sample>();
        var loaded = new HashSet<Long>();
        int chunkX = center.getX() >> 4;
        int chunkZ = center.getZ() >> 4;
        var chunks = minecraft.level.getChunkSource();
        var probe = new BlockPos.MutableBlockPos();
        int step = IslandChart.STEP;
        for (int z = chunkZ - CHUNK_RADIUS; z <= chunkZ + CHUNK_RADIUS; z++) {
            for (int x = chunkX - CHUNK_RADIUS; x <= chunkX + CHUNK_RADIUS; x++) {
                LevelChunk chunk = chunks.getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) {
                    continue;
                }
                loaded.add(ChunkPos.asLong(x, z));
                for (int dz = step / 2; dz < 16; dz += step) {
                    for (int dx = step / 2; dx < 16; dx += step) {
                        int worldX = x * 16 + dx;
                        int worldZ = z * 16 + dz;
                        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, dx, dz);
                        while (IslandBand.at(top) != IslandBand.GROUND
                            && !isTerrain(chunk.getBlockState(probe.set(worldX, top, worldZ)))) {
                            top--;
                        }
                        IslandBand band = IslandBand.at(top);
                        if (band != IslandBand.GROUND) {
                            boolean dry = chunk.getBlockState(probe.set(worldX, top, worldZ)).getFluidState().isEmpty();
                            samples.add(new IslandChart.Sample(new BlockPos(worldX, top + 1, worldZ), band, dry));
                        }
                    }
                }
            }
        }
        nodes = IslandChart.nodes(samples, loaded);
    }

    private static boolean isTerrain(BlockState state) {
        return !state.getFluidState().isEmpty()
            || (state.canOcclude() && !state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xff101920);
        graphics.drawString(font, title, 12, 8, 0xffeff6f7);
        if (center == null || minecraft.player == null) {
            return;
        }
        BlockPos position = minecraft.player.blockPosition();
        graphics.drawString(font, Component.translatable("screen.island_test.position",
            position.getX(), position.getY(), position.getZ()), 12, 21, PLAYER_COLOR);
        graphics.drawString(font, bandIndex == 0 ? Component.translatable("screen.island_test.all")
            : bandLabel(BANDS[bandIndex - 1]), 12, 34, 0xff9bd9cb);
        graphics.fill(9, MAP_TOP, width - 9, height - MAP_BOTTOM, 0xff182832);

        Projection p = projection();
        graphics.enableScissor(9, MAP_TOP, width - 9, height - MAP_BOTTOM);
        for (int index = 0; index < BANDS.length; index++) {
            if (bandIndex == 0 || bandIndex == index + 1) {
                drawGuide(graphics, p, BANDS[index], index + 1);
            }
        }
        visible.clear();
        for (IslandChart.Node node : nodes) {
            if (bandIndex == 0 || node.band() == BANDS[bandIndex - 1]) {
                visible.add(node);
            }
        }
        visible.sort(Comparator.comparingDouble(n -> p.depth(n.position())));
        for (IslandChart.Node node : visible) {
            drawNode(graphics, p.point(node.position()), node);
        }
        if (visible.isEmpty()) {
            graphics.drawCenteredString(font, Component.translatable("screen.island_test.no_terrain"),
                width / 2, (MAP_TOP + height - MAP_BOTTOM) / 2, 0xffa9c2cc);
        }
        Point player = p.point(position);
        graphics.fill(player.x - 5, player.y - 5, player.x + 6, player.y + 6, 0xff101920);
        graphics.fill(player.x - 3, player.y - 1, player.x + 4, player.y + 2, PLAYER_COLOR);
        graphics.fill(player.x - 1, player.y - 3, player.x + 2, player.y + 4, PLAYER_COLOR);
        Point compass = new Point(width - 38, MAP_TOP + 27);
        Point north = new Point(compass.x + Math.round(p.sin * 16), compass.y - Math.round(p.cos * 16));
        line(graphics, compass, north, 0xffb9d1da);
        graphics.drawCenteredString(font, Component.translatable("screen.island_test.north"),
            north.x, north.y - 8, 0xffd9eaf1);
        graphics.disableScissor();

        graphics.drawString(font, Component.translatable("screen.island_test.legend"),
            12, height - 58, 0xffa9c2cc);
        if (target != null) {
            var pos = target.position();
            var kind = Component.translatable("screen.island_test.kind." + target.kind().name().toLowerCase(Locale.ROOT));
            var coords = Component.translatable("screen.island_test.node", kind, pos.getX(), pos.getY(), pos.getZ());
            if (target.partial()) {
                coords.append(Component.translatable("screen.island_test.partial"));
            }
            graphics.drawString(font, coords, 12, height - 47, SELECTED_COLOR);
        }
        graphics.drawString(font, Component.translatable("screen.island_test.route_unavailable"),
            12, height - 35, 0xffa9c2cc);
        graphics.drawString(font, Component.translatable("screen.island_test.controls"),
            12, height - 23, 0xffa9c2cc);
        graphics.drawString(font, Component.translatable(minecraft.player.hasPermissions(2)
            ? "screen.island_test.teleport" : "screen.island_test.view_only"), 12, height - 11, 0xffa9c2cc);
    }

    private static Component bandLabel(IslandBand band) {
        return Component.translatable("screen.island_test.band." + band.key);
    }

    private Projection projection() {
        int y = bandIndex == 0 ? 400 : BANDS[bandIndex - 1].center();
        float span = bandIndex == 0 ? 405 : 242;
        float scale = zoom * Math.max(.12f, Math.min((width - 20) / 560f, (height - 122) / span));
        return new Projection(width / 2f, (MAP_TOP + height - MAP_BOTTOM) / 2f, center, y,
            (float) Math.cos(yaw), (float) Math.sin(yaw), scale, bandIndex == 0 ? .093f : .55f);
    }

    private void drawGuide(GuiGraphics graphics, Projection p, IslandBand band, int label) {
        Point nw = p.point(center.offset(-GUIDE_RADIUS, band.center() - center.getY(), -GUIDE_RADIUS));
        Point ne = p.point(center.offset(GUIDE_RADIUS, band.center() - center.getY(), -GUIDE_RADIUS));
        Point se = p.point(center.offset(GUIDE_RADIUS, band.center() - center.getY(), GUIDE_RADIUS));
        Point sw = p.point(center.offset(-GUIDE_RADIUS, band.center() - center.getY(), GUIDE_RADIUS));
        int color = 0x80000000 | band.color;
        line(graphics, nw, ne, color);
        line(graphics, ne, se, color);
        line(graphics, se, sw, color);
        line(graphics, sw, nw, color);
        graphics.drawString(font, Integer.toString(label), nw.x + 3, nw.y - 9, 0xff000000 | band.color);
    }

    private static void line(GuiGraphics graphics, Point a, Point b, int color) {
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(a.x, a.y, 0);
        pose.mulPose(Axis.ZP.rotation((float) Math.atan2(b.y - a.y, b.x - a.x)));
        graphics.fill(0, 0, (int) Math.hypot(b.x - a.x, b.y - a.y), 1, color);
        pose.popPose();
    }

    private void drawNode(GuiGraphics graphics, Point point, IslandChart.Node node) {
        int x = point.x;
        int y = point.y;
        int color = 0xff000000 | node.band().color;
        if (node.equals(target)) {
            graphics.renderOutline(x - 8, y - 8, 17, 17, SELECTED_COLOR);
        }
        switch (node.kind()) {
            case LARGE -> {
                graphics.fill(x - 6, y - 6, x + 7, y + 7, 0xff101920);
                graphics.fill(x - 4, y - 4, x + 5, y + 5, color);
            }
            case GROUP -> {
                graphics.fill(x - 2, y - 5, x + 3, y, color);
                graphics.fill(x - 6, y, x - 1, y + 5, color);
                graphics.fill(x + 2, y, x + 7, y + 5, color);
            }
            case SINGLE -> graphics.fill(x - 2, y - 2, x + 3, y + 3, color);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            dragged = false;
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            yaw += (float) dx * .014f;
            dragged = true;
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (!dragged && center != null && x >= 9 && x < width - 9 && y >= MAP_TOP && y < height - MAP_BOTTOM) {
                select(x, y);
            }
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    private void select(double x, double y) {
        Projection p = projection();
        target = null;
        double best = 64;
        for (int index = visible.size() - 1; index >= 0; index--) {
            IslandChart.Node node = visible.get(index);
            if (bandIndex != 0 && node.band() != BANDS[bandIndex - 1]) {
                continue;
            }
            Point point = p.point(node.position());
            double distance = Math.pow(point.x - x, 2) + Math.pow(point.y - y, 2);
            if (distance < best) {
                best = distance;
                target = node;
            }
        }
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        zoom = Math.clamp(zoom + (float) vertical * .14f, .55f, 3.2f);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_4) {
            bandIndex = key - GLFW.GLFW_KEY_0;
            target = null;
            return true;
        }
        if (key == GLFW.GLFW_KEY_R) {
            refresh();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER && target != null && minecraft.player != null
            && minecraft.player.hasPermissions(2) && minecraft.getConnection() != null) {
            BlockPos pos = target.position();
            minecraft.getConnection().sendCommand("islandmap " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            onClose();
            return true;
        }
        if (IslandMapClient.OPEN.matches(key, scanCode)) {
            onClose();
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private record Point(int x, int y) {}

    private record Projection(float screenX, float screenY, BlockPos center, int referenceY,
                              float cos, float sin, float scale, float vertical) {
        Point point(BlockPos pos) {
            int dx = pos.getX() - center.getX();
            int dz = pos.getZ() - center.getZ();
            return new Point(Math.round(screenX + scale * (cos * dx - sin * dz)),
                Math.round(screenY + scale * (.48f * (sin * dx + cos * dz) - vertical * (pos.getY() - referenceY))));
        }

        float depth(BlockPos pos) {
            return sin * (pos.getX() - center.getX()) + cos * (pos.getZ() - center.getZ())
                + vertical * (pos.getY() - referenceY);
        }
    }
}
