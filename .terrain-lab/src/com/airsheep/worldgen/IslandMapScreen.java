package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

final class IslandMapScreen extends Screen {
    private static final int MAP_TOP = 51;
    private static final int MAP_BOTTOM = 63;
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
    private float pitch = .6f;
    private float panY;
    private float zoom = 1;
    private int range = 2;
    private int playRange = 2;
    private int debugRange = IslandMapNetwork.DEBUG_RANGE;
    private boolean showLegs = true;
    private boolean stationsOnly;
    private IslandClimbGraph graph = IslandClimbGraph.EMPTY;
    private IslandClimbGraph.Leg selectedLeg;
    private IslandMapTile.Window displayWindow;
    private IslandMapTile.Window terrainWindow;
    private List<IslandMapTile> displayTiles = List.of();
    private List<IslandMapTile> terrainTiles = List.of();
    private List<IslandMapTile> displayPriority = List.of();
    private List<IslandMapTile> terrainPriority = List.of();
    private List<IslandChart.Node> routeTerrain = List.of();
    private BlockPos priorityCenter;
    private int seenRevision = -1;
    private int loadedTerrain;
    private int loadedStations;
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
        if (minecraft == null || minecraft.player == null || minecraft.getConnection() == null) {
            return;
        }
        center = minecraft.player.blockPosition().atY(0);
        panY = 0;
        target = null;
        selectedLeg = null;
        updateTiles();
    }

    private int viewportRadius() {
        return IslandMapNetwork.width(range) / 2;
    }

    private void moveCenter(int x, int z) {
        BlockPos player = minecraft.player.blockPosition();
        int limit = IslandMapTile.MAX_PAN;
        center = new BlockPos(Math.clamp(x, player.getX() - limit, player.getX() + limit), 0,
            Math.clamp(z, player.getZ() - limit, player.getZ() + limit));
        if (target != null && !inRegion(target)) {
            target = null;
        }
        if (selectedLeg != null && !visibleLeg(selectedLeg)) {
            selectedLeg = null;
        }
    }

    private void pan(double dx, double dy) {
        if (center == null || minecraft.player == null) {
            return;
        }
        Projection p = projection();
        double across = dx / p.scale;
        double depth = 0;
        if (Math.abs(p.tilt) >= .15) {
            depth = dy / (p.scale * p.tilt);
        } else {
            panY = Math.clamp(panY + (float) dy, -height / 3f, height / 3f);
        }
        moveCenter((int) Math.round(center.getX() - (p.cos * across + p.sin * depth)),
            (int) Math.round(center.getZ() - (-p.sin * across + p.cos * depth)));
    }

    private void updateTiles() {
        if (center == null) {
            return;
        }
        var display = IslandMapTile.Window.around(center, viewportRadius());
        var terrain = debug() ? IslandMapTile.Window.around(center, viewportRadius() + IslandMapTile.ROUTE_MARGIN) : display;
        boolean changed = !display.equals(displayWindow) || !terrain.equals(terrainWindow);
        if (changed) {
            displayWindow = display;
            terrainWindow = terrain;
            displayTiles = display.tiles();
            terrainTiles = debug() ? terrain.tiles() : displayTiles;
        }
        if (changed || !center.equals(priorityCenter)) {
            priorityCenter = center;
            var byDistance = Comparator.comparingLong((IslandMapTile tile) -> tile.distanceSquared(center));
            displayPriority = displayTiles.stream().sorted(byDistance).toList();
            if (debug()) {
                var displayed = new HashSet<>(displayTiles);
                var prioritized = new ArrayList<>(displayPriority);
                terrainTiles.stream().filter(tile -> !displayed.contains(tile)).sorted(byDistance).forEach(prioritized::add);
                terrainPriority = prioritized;
            } else {
                terrainPriority = displayPriority;
            }
        }
        int revision = IslandChartCache.revision();
        if (changed || revision != seenRevision) {
            seenRevision = revision;
            var view = IslandChartCache.view(displayTiles, terrainTiles, debug());
            loadedTerrain = view.terrainReady();
            loadedStations = view.stationReady();
            var combined = new ArrayList<>(view.terrain());
            combined.addAll(view.stations());
            nodes = combined;
            var nextRouteTerrain = debug() ? view.terrain() : List.<IslandChart.Node>of();
            if (!routeTerrain.equals(nextRouteTerrain)) {
                routeTerrain = nextRouteTerrain;
                graph = debug() ? IslandClimbGraph.build(routeTerrain) : IslandClimbGraph.EMPTY;
                if (selectedLeg != null && !graph.legs.contains(selectedLeg)) {
                    selectedLeg = null;
                }
            }
            if (target != null && target.kind().isStation()) {
                long stationChunk = target.stationChunk();
                target = view.stations().stream().filter(node -> node.stationChunk() == stationChunk)
                    .findFirst().filter(this::inRegion).orElse(null);
            }
        }
        IslandChartCache.request(terrainPriority, displayPriority, debug());
    }

    private boolean debug() {
        return IslandMapNetwork.debug(range);
    }

    private boolean canDebug() {
        return minecraft.player != null
            && (minecraft.getSingleplayerServer() != null || minecraft.player.hasPermissions(2));
    }

    @Override
    public void tick() {
        if (center == null) {
            refresh();
        } else {
            updateTiles();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xff101920);
        Component heading = debug() ? Component.translatable("screen.island_test.debug_title") : title;
        graphics.drawString(font, heading, 12, 8, 0xffeff6f7);
        if (center == null || minecraft.player == null) {
            return;
        }
        BlockPos position = minecraft.player.blockPosition();
        graphics.drawString(font, Component.translatable("screen.island_test.position",
            position.getX(), position.getY(), position.getZ()), 12, 21, PLAYER_COLOR);
        var bandText = bandIndex == 0 ? Component.translatable("screen.island_test.all") : bandLabel(BANDS[bandIndex - 1]);
        graphics.drawString(font, Component.translatable("screen.island_test.region", bandText,
            IslandMapNetwork.width(range)), 12, 34, 0xff9bd9cb);
        if (loadedTerrain < displayTiles.size() || debug() && loadedStations < displayTiles.size()) {
            Component progress = debug() ? Component.translatable("screen.island_test.debug_tiles_progress",
                loadedTerrain, displayTiles.size(), loadedStations, displayTiles.size())
                : Component.translatable("screen.island_test.tiles_progress", loadedTerrain, displayTiles.size());
            graphics.drawString(font, progress, width - 12 - font.width(progress), 34, 0xff9bd9cb);
        }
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
            if (inRegion(node) && (bandIndex == 0 || node.band() == BANDS[bandIndex - 1])) {
                if (!debug() || !stationsOnly || node.kind().isStation()) {
                    visible.add(node);
                }
            }
        }
        int stations = (int) visible.stream().filter(node -> node.kind() == IslandChart.Kind.STATION).count();
        long planned = visible.stream().filter(node -> node.kind() == IslandChart.Kind.STATION_PLANNED).count();
        Component known = debug()
            ? Component.translatable("screen.island_test.debug_counts", stations + planned, stations, planned)
            : Component.translatable("screen.island_test.known_stations", stations);
        visible.sort(Comparator.comparingDouble(n -> p.depth(n.position())));
        if (debug() && showLegs && !stationsOnly) {
            drawLegs(graphics, p);
        }
        drawModels(graphics, p);
        if (target != null) {
            var mark = p.point(target.position());
            graphics.renderOutline(mark.x - 9, mark.y - 10, 19, 20, SELECTED_COLOR);
        }
        if (visible.isEmpty()) {
            boolean loadingStations = debug() && stationsOnly && loadedStations < displayTiles.size();
            String message = loadingStations ? "debug_loading" : loadedTerrain < displayTiles.size() ? "loading"
                : debug() && stationsOnly ? "debug_no_stations" : "no_terrain";
            graphics.drawCenteredString(font, Component.translatable("screen.island_test." + message),
                width / 2, (MAP_TOP + height - MAP_BOTTOM) / 2, 0xffa9c2cc);
        }
        Point player = p.point(position);
        graphics.fill(player.x - 5, player.y - 5, player.x + 6, player.y + 6, 0xff101920);
        graphics.fill(player.x - 3, player.y - 1, player.x + 4, player.y + 2, PLAYER_COLOR);
        graphics.fill(player.x - 1, player.y - 3, player.x + 2, player.y + 4, PLAYER_COLOR);
        Point compass = new Point(width - 38, MAP_TOP + 27);
        Point north = new Point(compass.x + Math.round(p.sin * 16), compass.y - Math.round(p.cos * p.tilt * 16));
        line(graphics, compass, north, 0xffb9d1da);
        graphics.drawCenteredString(font, Component.translatable("screen.island_test.north"),
            north.x, north.y - 8, 0xffd9eaf1);
        graphics.disableScissor();
        graphics.drawString(font, known, width - 12 - font.width(known), 8, 0xffffcf79);

        graphics.drawString(font, Component.translatable(debug() ? "screen.island_test.debug_legend" : "screen.island_test.legend"),
            12, height - 58, 0xffa9c2cc);
        if (target != null) {
            var pos = target.position();
            var kind = Component.translatable("screen.island_test.kind." + target.kind().name().toLowerCase(Locale.ROOT));
            var coords = Component.translatable("screen.island_test.node", kind, pos.getX(), pos.getY(), pos.getZ());
            if (debug() && !target.kind().isStation()) {
                coords.append(Component.translatable("screen.island_test.debug_node_info", target.members(), graph.adjacent(target).size()));
            }
            if (target.partial()) {
                coords.append(Component.translatable("screen.island_test.partial"));
            }
            graphics.drawString(font, coords, 12, height - 47, SELECTED_COLOR);
        }
        if (debug() && selectedLeg != null) {
            graphics.drawString(font, Component.translatable("screen.island_test.debug_leg_info",
                selectedLeg.from().band().ordinal(), selectedLeg.to().band().ordinal(),
                selectedLeg.horizontal(), selectedLeg.rise(), graph.chain(selectedLeg).size()),
                12, height - 47, SELECTED_COLOR);
        }
        graphics.drawString(font, Component.translatable(debug() ? "screen.island_test.debug_help" : "screen.island_test.region_help"),
            12, height - 35, 0xffa9c2cc);
        graphics.drawString(font, Component.translatable("screen.island_test.controls"),
            12, height - 23, 0xffa9c2cc);
        String footer = debug() ? "debug_footer" : canDebug() ? "debug_access"
            : minecraft.player.hasPermissions(2) ? "teleport" : "view_only";
        graphics.drawString(font, Component.translatable("screen.island_test." + footer), 12, height - 11, 0xffa9c2cc);
    }

    private boolean inRegion(IslandChart.Node node) {
        int radius = viewportRadius();
        long dx = (long) node.position().getX() - center.getX();
        long dz = (long) node.position().getZ() - center.getZ();
        return dx >= -radius && dx < radius && dz >= -radius && dz < radius;
    }

    private boolean visibleLeg(IslandClimbGraph.Leg leg) {
        return (inRegion(leg.from()) || inRegion(leg.to()))
            && (bandIndex == 0 || leg.from().band().ordinal() == bandIndex || leg.to().band().ordinal() == bandIndex);
    }

    private void drawLegs(GuiGraphics graphics, Projection p) {
        if (graph.legs.isEmpty()) {
            return;
        }
        List<IslandClimbGraph.Leg> selected = selectedLeg != null ? graph.chain(selectedLeg)
            : target != null ? graph.adjacent(target) : List.of();
        graphics.flush();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        var mesh = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (var leg : graph.legs) {
            if (visibleLeg(leg)) {
                drawLeg(mesh, p, leg, 0xa9ef9f5a, .55f);
            }
        }
        for (var leg : selected) {
            drawLeg(mesh, p, leg, 0xffffce83, 1.15f);
        }
        var buffer = mesh.build();
        if (buffer != null) {
            BufferUploader.drawWithShader(buffer);
        }
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
    }

    private static void drawLeg(BufferBuilder mesh, Projection p, IslandClimbGraph.Leg leg, int color, float thickness) {
        Point a = p.point(leg.from().position());
        Point b = p.point(leg.to().position());
        drawSegment(mesh, a, b, color, thickness);
        double dx = b.x - a.x;
        double dy = b.y - a.y;
        double distance = Math.hypot(dx, dy);
        if (distance < 14) {
            return;
        }
        double ux = dx / distance;
        double uy = dy / distance;
        Point tip = new Point((int) (a.x + .70 * dx), (int) (a.y + .70 * dy));
        drawSegment(mesh, tip, new Point((int) (tip.x - ux * 5 - uy * 3), (int) (tip.y - uy * 5 + ux * 3)),
            color, thickness);
        drawSegment(mesh, tip, new Point((int) (tip.x - ux * 5 + uy * 3), (int) (tip.y - uy * 5 - ux * 3)),
            color, thickness);
    }

    private static void drawSegment(BufferBuilder mesh, Point a, Point b, int color, float thickness) {
        float dx = b.x - a.x;
        float dy = b.y - a.y;
        float length = (float) Math.hypot(dx, dy);
        if (length == 0) {
            return;
        }
        float nx = -dy * thickness / length;
        float ny = dx * thickness / length;
        mesh.addVertex(a.x + nx, a.y + ny, 0).setColor(color);
        mesh.addVertex(b.x + nx, b.y + ny, 0).setColor(color);
        mesh.addVertex(b.x - nx, b.y - ny, 0).setColor(color);
        mesh.addVertex(a.x + nx, a.y + ny, 0).setColor(color);
        mesh.addVertex(b.x - nx, b.y - ny, 0).setColor(color);
        mesh.addVertex(a.x - nx, a.y - ny, 0).setColor(color);
    }

    private static Component bandLabel(IslandBand band) {
        return Component.translatable("screen.island_test.band." + band.key);
    }

    private Projection projection() {
        int y = bandIndex == 0 ? 400 : BANDS[bandIndex - 1].center();
        float span = IslandMapNetwork.width(range);
        float tilt = (float) Math.sin(pitch);
        float elevation = (float) Math.cos(pitch);
        float vertical = bandIndex == 0 ? span / 4800f : span / 1700f;
        float extent = 1.415f * span * Math.abs(tilt) + (bandIndex == 0 ? 2400 : 120) * vertical * elevation;
        float scale = zoom * Math.min(Math.max(1, width - 24) / (1.48f * span),
            Math.max(1, height - 126) / Math.max(span / 3, extent));
        return new Projection(width / 2f, (MAP_TOP + height - MAP_BOTTOM) / 2f + panY, center, y,
            (float) Math.cos(yaw), (float) Math.sin(yaw), scale, tilt, elevation, vertical);
    }

    private void drawGuide(GuiGraphics graphics, Projection p, IslandBand band, int label) {
        int radius = IslandMapNetwork.width(range) / 2;
        int dy = band.center() - center.getY();
        Point nw = p.point(center.offset(-radius, dy, -radius));
        Point ne = p.point(center.offset(radius, dy, -radius));
        Point se = p.point(center.offset(radius, dy, radius));
        Point sw = p.point(center.offset(-radius, dy, radius));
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

    private void drawModels(GuiGraphics graphics, Projection p) {
        if (visible.isEmpty()) {
            return;
        }
        graphics.flush();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        var mesh = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        float model = debug() ? Math.clamp(zoom * .56f, .48f, 1f) : 1;
        for (IslandChart.Node node : visible) {
            Point center = p.point(node.position());
            int color = node.band().color;
            switch (node.kind()) {
                case LARGE -> voxel(mesh, p, center, 0, 0, 7 * model, 5 * model, color);
                case SINGLE -> voxel(mesh, p, center, 0, 0, 3 * model, 2 * model, color);
                case GROUP -> {
                    voxel(mesh, p, center, -4 * model, -3 * model, 2.5f * model, 2 * model, color);
                    voxel(mesh, p, center, 0, 3 * model, 3 * model, 3 * model, color);
                    voxel(mesh, p, center, 4 * model, -model, 2.5f * model, 2 * model, color);
                }
                case STATION -> voxel(mesh, p, center, 0, 0, 4.5f, 7, 0xffc26a);
                case STATION_PLANNED -> voxel(mesh, p, center, 0, 0, 3.5f, 5, 0xc7dde5);
            }
        }
        BufferUploader.drawWithShader(mesh.buildOrThrow());
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        for (IslandChart.Node node : visible) {
            if (node.kind().isStation()) {
                Point pos = p.point(node.position());
                boolean generated = node.kind() == IslandChart.Kind.STATION;
                var glyph = Component.translatable(generated ? "screen.island_test.station_glyph" : "screen.island_test.planned_glyph");
                graphics.drawCenteredString(font, glyph, pos.x, pos.y - 10, generated ? 0xffffcf79 : 0xffc7dde5);
            }
        }
    }

    private static void voxel(BufferBuilder mesh, Projection p, Point center, float x, float z,
                              float radius, float thickness, int color) {
        Point[] top = corners(p, center, x, z, radius, 2);
        Point[] bottom = corners(p, center, x, z, radius * .62f, 2 - thickness);
        if (p.cos > 0) {
            quad(mesh, top[2], top[3], bottom[3], bottom[2], shade(color, .58f));
        } else {
            quad(mesh, top[0], top[1], bottom[1], bottom[0], shade(color, .58f));
        }
        if (p.sin > 0) {
            quad(mesh, top[1], top[2], bottom[2], bottom[1], shade(color, .43f));
        } else {
            quad(mesh, top[3], top[0], bottom[0], bottom[3], shade(color, .43f));
        }
        if (p.tilt < 0) {
            quad(mesh, bottom[0], bottom[1], bottom[2], bottom[3], shade(color, .66f));
        } else {
            quad(mesh, top[0], top[1], top[2], top[3], 0xff000000 | color);
        }
    }

    private static Point[] corners(Projection p, Point point, float x, float z, float r, float height) {
        return new Point[] { modelPoint(p, point, x-r, height, z-r), modelPoint(p, point, x+r, height, z-r),
            modelPoint(p, point, x+r, height, z+r), modelPoint(p, point, x-r, height, z+r) };
    }

    private static Point modelPoint(Projection p, Point point, float x, float height, float z) {
        return new Point(Math.round(point.x + p.cos*x - p.sin*z),
            Math.round(point.y + p.tilt*(p.sin*x + p.cos*z) - p.elevation*height));
    }

    private static int shade(int color, float amount) {
        return 0xff000000 | ((int)((color >> 16 & 255) * amount) << 16)
            | ((int)((color >> 8 & 255) * amount) << 8) | (int)((color & 255) * amount);
    }

    private static void quad(BufferBuilder mesh, Point a, Point b, Point c, Point d, int color) {
        mesh.addVertex(a.x, a.y, 0).setColor(color);
        mesh.addVertex(b.x, b.y, 0).setColor(color);
        mesh.addVertex(c.x, c.y, 0).setColor(color);
        mesh.addVertex(a.x, a.y, 0).setColor(color);
        mesh.addVertex(c.x, c.y, 0).setColor(color);
        mesh.addVertex(d.x, d.y, 0).setColor(color);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            dragged = false;
            return true;
        }
        return button == GLFW.GLFW_MOUSE_BUTTON_RIGHT || button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE
            || super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            yaw -= (float) dx * .014f;
            pitch = Math.clamp(pitch + (float) dy * .014f, -.55f, (float) Math.PI / 2);
            dragged = true;
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT || button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            pan(dx, dy);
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
        selectedLeg = null;
        double best = debug() ? 20 : 64;
        for (int index = visible.size() - 1; index >= 0; index--) {
            IslandChart.Node node = visible.get(index);
            if (bandIndex != 0 && node.band() != BANDS[bandIndex - 1]) {
                continue;
            }
            Point point = p.point(node.position());
            double dx = point.x - x;
            double distance = dx * dx + Math.pow(point.y - y, 2);
            if (node.kind().isStation()) {
                distance = Math.min(distance, dx * dx + Math.pow(point.y - 7 - y, 2));
            }
            if (distance < best) {
                best = distance;
                target = node;
            }
        }
        if (target == null && debug() && showLegs && !stationsOnly) {
            double nearest = 16;
            for (var leg : graph.legs) {
                if (visibleLeg(leg)) {
                    double distance = segmentDistanceSquared(x, y, p.point(leg.from().position()), p.point(leg.to().position()));
                    if (distance < nearest) {
                        nearest = distance;
                        selectedLeg = leg;
                    }
                }
            }
        }
    }

    private static double segmentDistanceSquared(double x, double y, Point a, Point b) {
        double dx = b.x - a.x;
        double dy = b.y - a.y;
        double length = dx * dx + dy * dy;
        double t = length == 0 ? 0 : Math.clamp(((x - a.x) * dx + (y - a.y) * dy) / length, 0, 1);
        double gapX = x - (a.x + t * dx);
        double gapY = y - (a.y + t * dy);
        return gapX * gapX + gapY * gapY;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        float oldZoom = zoom;
        zoom = Math.clamp(zoom * (float) Math.pow(1.16, vertical), .45f, 8f);
        float ratio = zoom / oldZoom;
        if (ratio != 1) {
            pan((x - width / 2f) * (1 - ratio), (y - (MAP_TOP + height - MAP_BOTTOM) / 2f - panY) * (1 - ratio));
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_4) {
            bandIndex = key - GLFW.GLFW_KEY_0;
            target = null;
            selectedLeg = null;
            return true;
        }
        if (key == GLFW.GLFW_KEY_D && canDebug()) {
            if (debug()) {
                debugRange = range;
                range = playRange;
            } else {
                playRange = range;
                range = debugRange;
            }
            zoom = 1;
            panY = 0;
            target = null;
            selectedLeg = null;
            updateTiles();
            return true;
        }
        if (key == GLFW.GLFW_KEY_G && debug()) {
            stationsOnly = !stationsOnly;
            target = null;
            selectedLeg = null;
            return true;
        }
        if (key == GLFW.GLFW_KEY_L && debug()) {
            showLegs = !showLegs;
            selectedLeg = null;
            return true;
        }
        if (key == GLFW.GLFW_KEY_T) {
            pitch = pitch > 1.45f ? .6f : (float) Math.PI / 2;
            return true;
        }
        if (center != null) {
            if (key == GLFW.GLFW_KEY_V) {
                range = IslandMapNetwork.nextRange(range);
                panY = 0;
                zoom = 1;
                target = null;
                selectedLeg = null;
                updateTiles();
                return true;
            }
            if (key == GLFW.GLFW_KEY_R) {
                refresh();
                return true;
            }
            int east = (key == GLFW.GLFW_KEY_RIGHT ? 1 : 0) - (key == GLFW.GLFW_KEY_LEFT ? 1 : 0);
            int south = (key == GLFW.GLFW_KEY_DOWN ? 1 : 0) - (key == GLFW.GLFW_KEY_UP ? 1 : 0);
            if (east != 0 || south != 0) {
                int stride = IslandMapTile.SIZE;
                panY = 0;
                moveCenter(center.getX() + stride * east, center.getZ() + stride * south);
                updateTiles();
                return true;
            }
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
                              float cos, float sin, float scale, float tilt, float elevation, float vertical) {
        Point point(BlockPos pos) {
            int dx = pos.getX() - center.getX();
            int dz = pos.getZ() - center.getZ();
            return new Point(Math.round(screenX + scale * (cos * dx - sin * dz)),
                Math.round(screenY + scale * (tilt * (sin * dx + cos * dz) - elevation * vertical * (pos.getY() - referenceY))));
        }

        float depth(BlockPos pos) {
            return elevation * (sin * (pos.getX() - center.getX()) + cos * (pos.getZ() - center.getZ()))
                + tilt * vertical * (pos.getY() - referenceY);
        }
    }
}
