package dev.createnetworklogistics;

import java.util.List;
import java.util.Optional;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.lwjgl.glfw.GLFW;

final class BeaconMapScreen extends AbstractContainerScreen<BeaconMapMenu> {
    private static final int MAP_X = 8, MAP_Y = 38, LIST_X = 158, LIST_Y = 53, LIST_RIGHT = 282;
    private static final int ROW_HEIGHT = 19, ROWS = 6;
    private static final int INK = 0xFF3D2C20, MUTED = 0xFF66503D, CREAM = 0xFFFAE7BC;
    private Button previous;
    private Button next;
    private int scroll;
    private String shownDimension = "";
    private BeaconMapView listedView;
    private List<BeaconMapView.Signal> reachable = List.of();
    private BeaconMapView.Viewport viewport;
    private boolean dragging;
    private double dragDistance;
    private int queryDelay;

    BeaconMapScreen(BeaconMapMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 290;
        imageHeight = 188;
    }

    @Override
    protected void init() {
        super.init();
        previous = addRenderableWidget(Button.builder(Component.literal("‹"), button -> changeDimension(-1))
                .bounds(leftPos + 144, topPos + 7, 18, 16).build());
        next = addRenderableWidget(Button.builder(Component.literal("›"), button -> changeDimension(1))
                .bounds(leftPos + 264, topPos + 7, 18, 16).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        BeaconMapView view = menu.view;
        if (view != listedView) {
            listedView = view;
            reachable = view == null ? List.of() : view.signals().stream().filter(signal -> signal.reachable() != 0).toList();
            if (view != null && !shownDimension.equals(view.dimension().toString())) {
                shownDimension = view.dimension().toString();
                viewport = null;
                scroll = 0;
            }
            scroll = Math.min(scroll, Math.max(0, reachable.size() - ROWS));
        }
        previous.active = next.active = view != null && view.dimensions().size() > 1;
        super.render(graphics, mouseX, mouseY, partialTick);
        BeaconMapView.Signal hovered = signalAt(mouseX, mouseY);
        if (hovered != null) {
            var point = hovered.position();
            graphics.renderTooltip(font, List.of(hovered.label(), state(hovered),
                    Component.literal("X %.0f  Y %.0f  Z %.0f".formatted(point.x, point.y, point.z))),
                    Optional.empty(), mouseX, mouseY);
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        fill(graphics, 0, 0, imageWidth, imageHeight, 0xFF593D24);
        fill(graphics, 1, 1, imageWidth - 1, imageHeight - 1, 0xFFF2C77E);
        fill(graphics, 3, 3, imageWidth - 3, imageHeight - 3, 0xFFC18B4F);
        fill(graphics, 5, 5, imageWidth - 5, imageHeight - 5, CREAM);
        fill(graphics, 6, 25, imageWidth - 6, 26, 0xFFAE7D49);
        fill(graphics, LIST_X - 5, 37, LIST_X - 4, 179, 0xFFBC8F5B);
        text(graphics, title, 8, 10, 131, INK);
        BeaconMapView view = menu.view;
        if (view != null) {
            String dimension = BeaconScreen.dimensionName(view.dimension().toString()).getString();
            graphics.drawCenteredString(font, font.plainSubstrByWidth(dimension, 96), leftPos + 213, topPos + 11, 0xFF564537);
        }
        int tier = menu.tier();
        var chart = mapView();
        double span = chart == null ? BeaconMapView.type(tier).range : chart.span();
        text(graphics, BeaconMapView.tierName(tier), 8, 28, 139, INK);
        text(graphics, MapCoverage.label(span, Double.POSITIVE_INFINITY), LIST_X, 28, LIST_RIGHT - LIST_X, MUTED);
        BeaconMapClient.draw(graphics, chart, leftPos + MAP_X, topPos + MAP_Y);
        text(graphics, label("accessible", view == null ? 0 : view.accessibleCount()), LIST_X, 42, LIST_RIGHT - LIST_X, INK);
        if (view == null || reachable.isEmpty()) {
            text(graphics, label(view == null ? "loading" : "no_accessible"), LIST_X, LIST_Y + 6, LIST_RIGHT - LIST_X, MUTED);
        }
        for (int row = 0; row < ROWS && scroll + row < reachable.size(); row++) {
            var signal = reachable.get(scroll + row);
            int y = LIST_Y + row * ROW_HEIGHT;
            if (inList(mouseX, mouseY) && mouseY >= topPos + y && mouseY < topPos + y + ROW_HEIGHT) {
                fill(graphics, LIST_X - 1, y, LIST_RIGHT - 4, y + ROW_HEIGHT, 0xFFE8C88E);
            }
            fill(graphics, LIST_X + 1, y + 3, LIST_X + 5, y + 7, BeaconMapClient.signalColor(signal));
            text(graphics, signal.label(), LIST_X + 9, y + 1, LIST_RIGHT - LIST_X - 15, INK);
            text(graphics, state(signal), LIST_X + 9, y + 10, LIST_RIGHT - LIST_X - 15, MUTED);
        }
        if (reachable.size() > ROWS) {
            int height = ROWS * ROW_HEIGHT;
            int thumb = Math.max(10, height * ROWS / reachable.size());
            int offset = (height - thumb) * scroll / (reachable.size() - ROWS);
            fill(graphics, LIST_RIGHT - 3, LIST_Y, LIST_RIGHT - 1, LIST_Y + height, 0xFFD3AF7D);
            fill(graphics, LIST_RIGHT - 3, LIST_Y + offset, LIST_RIGHT - 1, LIST_Y + offset + thumb, 0xFF8D6035);
        }
        if (view != null && view.unified()) {
            text(graphics, label("network_unified"), LIST_X, 174, LIST_RIGHT - LIST_X, MUTED);
        } else if (view != null && !view.local()) {
            text(graphics, label("remote"), LIST_X, 174, LIST_RIGHT - LIST_X, MUTED);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {}

    @Override
    protected void containerTick() {
        super.containerTick();
        if (!dragging && queryDelay > 0 && --queryDelay == 0 && menu.view != null) {
            menu.requestViewport(menu.view.dimensions().indexOf(shownDimension), viewport);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && menu.view != null) {
            if (inMap(x, y)) {
                dragging = true;
                dragDistance = 0;
                return true;
            }
            if (inList(x, y) && focusSignal((int) x, (int) y)) {
                return true;
            }
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && menu.view != null) {
            dragDistance += Math.abs(dx) + Math.abs(dy);
            if (dragDistance >= 3) {
                var view = mapView();
                double scale = view.span() / BeaconMapClient.PLOT_PIXELS;
                viewport = BeaconMapView.Viewport.of(view.center().x - dx * scale, view.center().z - dy * scale, view.span());
            }
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (dragging && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            dragging = false;
            if (dragDistance >= 3) {
                queryDelay = 1;
            } else if (inMap(x, y)) {
                focusSignal((int) x, (int) y);
            }
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    private boolean focusSignal(int x, int y) {
        var signal = signalAt(x, y);
        if (signal == null) {
            return false;
        }
        viewport = mapView().centeredOn(signal.position());
        queryDelay = 1;
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (inMap(x, y) && vertical != 0 && menu.view != null) {
            var view = mapView();
            double span = Math.clamp(view.span() * (vertical > 0 ? 0.8 : 1.25),
                    BeaconMapView.Viewport.MIN_SPAN, BeaconMapView.Viewport.MAX_SPAN);
            double offset = (view.span() - span) / BeaconMapClient.PLOT_PIXELS;
            viewport = BeaconMapView.Viewport.of(view.center().x + (x - leftPos - MAP_X - BeaconMapClient.PLOT_CENTER) * offset,
                    view.center().z + (y - topPos - MAP_Y - BeaconMapClient.PLOT_CENTER) * offset, span);
            queryDelay = 4;
            return true;
        }
        if (inList(x, y) && vertical != 0) {
            scroll = Math.clamp(scroll - (int) Math.signum(vertical), 0, Math.max(0, reachable.size() - ROWS));
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    private void changeDimension(int offset) {
        BeaconMapView view = menu.view;
        if (view != null && view.dimensions().size() > 1 && minecraft.gameMode != null) {
            int current = view.dimensions().indexOf(view.dimension().toString());
            int index = Math.floorMod(current + offset, view.dimensions().size());
            viewport = null;
            queryDelay = 0;
            menu.requestViewport(index, null);
            menu.view = null;
        }
    }

    private BeaconMapView mapView() {
        var view = menu.view;
        return view == null ? BeaconMapClient.currentGrid(menu.tier()) : viewport == null ? view : view.at(viewport);
    }

    private boolean inMap(double x, double y) {
        return x >= leftPos + MAP_X && x < leftPos + MAP_X + BeaconMapClient.SIZE
                && y >= topPos + MAP_Y && y < topPos + MAP_Y + BeaconMapClient.SIZE;
    }

    private BeaconMapView.Signal signalAt(int mouseX, int mouseY) {
        if (inList(mouseX, mouseY)) {
            int index = scroll + (mouseY - topPos - LIST_Y) / ROW_HEIGHT;
            return index < reachable.size() ? reachable.get(index) : null;
        }
        if (menu.view != null && inMap(mouseX, mouseY)) {
            var view = mapView();
            for (var signal : view.signals()) {
                var point = BeaconMapClient.point(view, signal.position());
                if (point != null && Math.abs(mouseX - leftPos - MAP_X - point.x()) <= 3
                        && Math.abs(mouseY - topPos - MAP_Y - point.y()) <= 3) {
                    return signal;
                }
            }
        }
        return null;
    }

    private boolean inList(double mouseX, double mouseY) {
        return mouseX >= leftPos + LIST_X && mouseX < leftPos + LIST_RIGHT
                && mouseY >= topPos + LIST_Y && mouseY < topPos + LIST_Y + ROWS * ROW_HEIGHT;
    }

    private static Component state(BeaconMapView.Signal signal) {
        return label(switch (signal.reachable()) {
            case BeaconMapView.BOTH -> "both";
            case BeaconMapView.SEND -> "send";
            case BeaconMapView.RECEIVE -> "receive";
            default -> signal.online() ? "isolated" : "offline";
        });
    }

    private static Component label(String key, Object... args) {
        return Component.translatable("logistics.beacon_map." + key, args);
    }

    private void text(GuiGraphics graphics, Component value, int x, int y, int width, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(value.getString(), width), leftPos + x, topPos + y, color, false);
    }

    private void fill(GuiGraphics graphics, int x, int y, int right, int bottom, int color) {
        graphics.fill(leftPos + x, topPos + y, leftPos + right, topPos + bottom, color);
    }
}
