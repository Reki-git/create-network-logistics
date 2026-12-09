package dev.createnetworklogistics;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

public final class BeaconMapClient {
    static final int SIZE = 142;
    private static final int FIRST = 10, LAST = SIZE - FIRST - 1, CENTER = SIZE / 2;
    static final int PLOT_PIXELS = LAST - FIRST;
    static final double PLOT_CENTER = (FIRST + LAST) / 2d;
    private static final ResourceLocation PAPER = ResourceLocation.withDefaultNamespace("textures/map/map_background.png");
    private static final List<OutlineColor> OUTLINE_COLORS = List.of(new OutlineColor(0xFF71AA79, 0xFF527E5C, 0),
            new OutlineColor(0xFF72A4C4, 0xFF527894, 2), new OutlineColor(0xFFD1A259, 0xFF9D7942, 4));
    private static final Map<InteractionHand, HeldMap> held = new EnumMap<>(InteractionHand.class);
    private static final Map<InteractionHand, Canvas> canvases = new EnumMap<>(InteractionHand.class);
    private static final Canvas screenCanvas = new Canvas();
    private static ClientLevel currentLevel;

    record Point(int x, int y) {}
    private record OutlineColor(int solid, int clipped, int dashPhase) {}

    private static final class HeldMap {
        final BeaconMapWarmup warmup = new BeaconMapWarmup();
        Object selection;
        BeaconMapView view;

        void observe(LocalPlayer player, InteractionHand hand) {
            Object current = BeaconMapItem.selection(player, hand);
            if (selection != current) {
                selection = current;
                view = null;
            }
            warmup.observe(current, player.level(), player.tickCount);
        }

        boolean ready(LocalPlayer player, InteractionHand hand, int tier) {
            return warmup.ready(BeaconMapItem.selection(player, hand), player.level(), player.tickCount)
                    && BeaconMapItem.tier(player.getItemInHand(hand)) == tier;
        }
    }

    static void receiveHeld(BeaconMapView view, CompoundTag data) {
        var client = Minecraft.getInstance();
        if (!view.local() || client.player == null || client.level == null
                || !client.level.dimension().location().equals(view.dimension())) {
            return;
        }
        tickHeld(client);
        if (data.contains("HeldHand")) {
            int handIndex = data.getInt("HeldHand");
            var hands = InteractionHand.values();
            if (handIndex < 0 || handIndex >= hands.length) {
                return;
            }
            var hand = hands[handIndex];
            var state = held.get(hand);
            if (state.selection != null && (hand == InteractionHand.OFF_HAND
                    || data.getInt("HeldSlot") == client.player.getInventory().selected)) {
                state.view = view;
            }
        } else {
            for (var hand : InteractionHand.values()) {
                if (BeaconMapItem.selection(client.player, hand) != null
                        && BeaconMapItem.tier(client.player.getItemInHand(hand)) == view.tier()) {
                    held.get(hand).view = view;
                }
            }
        }
    }

    static void tickHeld(Minecraft client) {
        if (currentLevel != client.level) {
            currentLevel = client.level;
            held.clear();
        }
        if (client.player != null && client.level != null) {
            for (var hand : InteractionHand.values()) {
                held.computeIfAbsent(hand, unused -> new HeldMap()).observe(client.player, hand);
            }
        }
    }

    static BeaconMapView currentGrid(int tier) {
        var client = Minecraft.getInstance();
        if (client.player == null || client.level == null) {
            return null;
        }
        Vec3 center = WorldPositions.project(client.level, client.player.position());
        return BeaconMapView.grid(tier, client.level.dimension().location(), center);
    }

    private static BeaconMapView heldView(InteractionHand hand, int tier) {
        var client = Minecraft.getInstance();
        var state = held.get(hand);
        if (client.player == null || currentLevel != client.level || state == null || !state.ready(client.player, hand, tier)) {
            return null;
        }
        var otherHand = hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        var other = held.get(otherHand);
        // The server sends only the main-hand snapshot when both hands hold the selected grade.
        var source = hand == InteractionHand.OFF_HAND && other != null && other.ready(client.player, otherHand, tier)
                && other.view != null && other.view.tier() == tier ? other : state;
        return source.view != null && source.view.tier() == tier ? source.view : null;
    }

    public static void renderHeld(PoseStack pose, MultiBufferSource buffers, int packedLight, ItemStack stack, InteractionHand hand) {
        if (!(stack.getItem() instanceof BeaconMapItem)) {
            return;
        }
        int tier = BeaconMapItem.tier(stack);
        var grid = currentGrid(tier);
        var snapshot = heldView(hand, tier);
        var view = snapshot == null || grid == null ? grid : snapshot.at(grid.center());
        ResourceLocation texture = canvases.computeIfAbsent(hand, unused -> new Canvas()).texture(view, snapshot == null);
        VertexConsumer vertices = buffers.getBuffer(RenderType.text(texture));
        var matrix = pose.last().pose();
        // Vanilla has already positioned the map and drawn its 142-pixel parchment at z=0.
        vertices.addVertex(matrix, -7, 135, -0.05f).setColor(-1).setUv(0, 1).setLight(packedLight);
        vertices.addVertex(matrix, 135, 135, -0.05f).setColor(-1).setUv(1, 1).setLight(packedLight);
        vertices.addVertex(matrix, 135, -7, -0.05f).setColor(-1).setUv(1, 0).setLight(packedLight);
        vertices.addVertex(matrix, -7, -7, -0.05f).setColor(-1).setUv(0, 0).setLight(packedLight);
    }

    static void draw(GuiGraphics graphics, BeaconMapView view, int x, int y) {
        graphics.blit(PAPER, x, y, SIZE, SIZE, 0f, 0f, 128, 128, 128, 128);
        graphics.blit(screenCanvas.texture(view, false), x, y, 0, 0, SIZE, SIZE, SIZE, SIZE);
    }

    static Point point(BeaconMapView view, Vec3 position) {
        if (!view.onMap(position)) {
            return null;
        }
        double scale = PLOT_PIXELS / view.span();
        return new Point((int) Math.round(PLOT_CENTER + (position.x - view.center().x) * scale),
                (int) Math.round(PLOT_CENTER + (position.z - view.center().z) * scale));
    }

    static int signalColor(BeaconMapView.Signal signal) {
        return switch (signal.reachable()) {
            case BeaconMapView.BOTH -> NetworkMenu.BEACON_BOTH;
            case BeaconMapView.SEND -> NetworkMenu.BEACON_SEND;
            case BeaconMapView.RECEIVE -> NetworkMenu.BEACON_RECEIVE;
            default -> signal.online() ? NetworkMenu.BEACON_ISOLATED : NetworkMenu.BEACON_OFFLINE;
        };
    }

    private static final class Canvas {
        private DynamicTexture image;
        private ResourceLocation id;
        private BeaconMapView lastView;
        private boolean lastPending;

        ResourceLocation texture(BeaconMapView view, boolean pending) {
            boolean firstDraw = image == null;
            if (firstDraw) {
                image = new DynamicTexture(SIZE, SIZE, true);
                id = Minecraft.getInstance().getTextureManager().register("create_network_logistics/beacon_map", image);
            }
            if (firstDraw || pending != lastPending || !Objects.equals(lastView, view)) {
                var pixels = image.getPixels();
                int[] colors = raster(view, pending);
                for (int i = 0; i < colors.length; i++) {
                    int argb = colors[i];
                    int abgr = (argb & 0xFF00FF00) | (argb & 0xFF) << 16 | (argb >>> 16 & 0xFF);
                    pixels.setPixelRGBA(i % SIZE, i / SIZE, abgr);
                }
                image.upload();
                lastView = view;
                lastPending = pending;
            }
            return id;
        }
    }

    static int[] raster(BeaconMapView view) {
        return raster(view, false);
    }

    static int[] raster(BeaconMapView view, boolean pending) {
        int[] image = new int[SIZE * SIZE];
        frame(image, 1, 0xFF56371E);
        frame(image, 2, 0xFFCE9852);
        frame(image, 3, 0xFFF1C57C);
        frame(image, 4, 0xFFAC7439);
        rectangle(image, 5, 5, SIZE - 6, SIZE - 6, MapCoverage.BACKGROUND);
        if (view != null) {
            MapCoverage.grid(FIRST, FIRST, PLOT_PIXELS, PLOT_PIXELS, view.center().x, view.center().z,
                    PLOT_PIXELS / view.span(), (vertical, pixel, color) -> line(image, FIRST, LAST, pixel, !vertical, color));
            if (view.unified()) {
                var color = OUTLINE_COLORS.getFirst();
                networkEdge(image, FIRST, LAST, FIRST, true, true, color);
                networkEdge(image, FIRST, LAST, LAST, true, true, color);
                networkEdge(image, FIRST, LAST, FIRST, false, true, color);
                networkEdge(image, FIRST, LAST, LAST, false, true, color);
            } else {
                int outlines = Math.min(view.networkBounds().size(), OUTLINE_COLORS.size());
                for (int i = outlines - 1; i >= 0; i--) {
                    drawNetworkBounds(image, view, view.networkBounds().get(i), OUTLINE_COLORS.get(i));
                }
            }
            for (var signal : view.signals().reversed()) {
                Point dot = point(view, signal.position());
                if (dot != null) {
                    marker(image, dot, signalColor(signal));
                }
            }
        }
        if (view == null || view.local()) {
            rectangle(image, CENTER - 4, CENTER, CENTER + 4, CENTER, MapCoverage.CURSOR);
            rectangle(image, CENTER, CENTER - 4, CENTER, CENTER + 4, MapCoverage.CURSOR);
        }
        if (pending) {
            for (int x = CENTER - 6; x <= CENTER + 6; x += 6) {
                rectangle(image, x - 1, LAST - 7, x + 1, LAST - 5, MapCoverage.CURSOR);
            }
        }
        return image;
    }

    private static void drawNetworkBounds(int[] image, BeaconMapView view, BeaconMapView.Bounds bounds, OutlineColor color) {
        int min = FIRST, max = LAST;
        double scale = PLOT_PIXELS / view.span();
        double left = PLOT_CENTER + (bounds.minX() - view.center().x) * scale;
        double right = PLOT_CENTER + (bounds.maxX() - view.center().x) * scale;
        double top = PLOT_CENTER + (bounds.minZ() - view.center().z) * scale;
        double bottom = PLOT_CENTER + (bounds.maxZ() - view.center().z) * scale;
        if (right < min || left > max || bottom < min || top > max) {
            return;
        }
        int x1 = (int) Math.round(Math.clamp(left, min, max));
        int x2 = (int) Math.round(Math.clamp(right, min, max));
        int y1 = (int) Math.round(Math.clamp(top, min, max));
        int y2 = (int) Math.round(Math.clamp(bottom, min, max));
        networkEdge(image, x1, x2, y1, true, top < min, color);
        networkEdge(image, x1, x2, y2, true, bottom > max, color);
        networkEdge(image, y1, y2, x1, false, left < min, color);
        networkEdge(image, y1, y2, x2, false, right > max, color);
    }

    private static void networkEdge(int[] image, int first, int last, int fixed, boolean horizontal, boolean beyond,
                                    OutlineColor color) {
        if (!beyond) {
            line(image, first, last, fixed, horizontal, color.solid());
            return;
        }
        // Offset the dashes so overlapping clipped edges can still show all three colors.
        int start = first - 1 + Math.floorMod(color.dashPhase() - (first - 1), 6);
        for (int point = start; point <= last; point += 6) {
            line(image, Math.max(first, point), Math.min(last, point + 1), fixed, horizontal, color.clipped());
        }
    }

    private static void marker(int[] image, Point dot, int color) {
        markerSquare(image, dot, 3, MapCoverage.MARKER_BORDER);
        markerSquare(image, dot, 2, color);
    }

    private static void markerSquare(int[] image, Point dot, int radius, int color) {
        rectangle(image, Math.max(FIRST, dot.x() - radius), Math.max(FIRST, dot.y() - radius),
                Math.min(LAST, dot.x() + radius), Math.min(LAST, dot.y() + radius), color);
    }

    private static void line(int[] image, int first, int last, int fixed, boolean horizontal, int color) {
        rectangle(image, horizontal ? first : fixed, horizontal ? fixed : first,
                horizontal ? last : fixed, horizontal ? fixed : last, color);
    }

    private static void frame(int[] image, int inset, int color) {
        int far = SIZE - inset - 1;
        line(image, inset, far, inset, true, color);
        line(image, inset, far, far, true, color);
        line(image, inset, far, inset, false, color);
        line(image, inset, far, far, false, color);
    }

    private static void rectangle(int[] image, int left, int top, int right, int bottom, int color) {
        for (int y = top; y <= bottom; y++) {
            Arrays.fill(image, y * SIZE + left, y * SIZE + right + 1, color);
        }
    }

    private BeaconMapClient() {}
}
