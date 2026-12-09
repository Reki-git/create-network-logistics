package dev.createnetworklogistics;

import static dev.createnetworklogistics.NetworkScreen.key;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

final class RouterMap {
    private static final int CONTROL_ROW = 17;
    private record Marker(int row, int x, int y, CompoundTag data) {}
    record Layout(int plotTop, int plotHeight, int selectionTop, int dimensionTop) {
        static Layout of(int top, int height, boolean multipleDimensions) {
            int plotHeight = height - CONTROL_ROW - (multipleDimensions ? CONTROL_ROW : 0);
            int selectionTop = top + plotHeight;
            return new Layout(top, plotHeight, selectionTop, selectionTop + CONTROL_ROW);
        }
    }

    private final List<Marker> markers = new ArrayList<>();
    private int left, top, width, height;
    private double originX, originZ, centerX, centerZ, scale;
    private boolean initialized;
    private boolean dragging;
    private double dragDistance;
    private UUID selected;
    private ListTag rows = new ListTag();
    private List<String> dimensions = List.of();
    private String homeDimension = "";
    private String dimension = "";
    private Layout layout = Layout.of(0, CONTROL_ROW * 2, false);

    void reset() {
        initialized = false;
        dragging = false;
        selected = null;
        dimension = "";
    }

    void render(GuiGraphics graphics, Font font, CompoundTag view, ListTag rows, int x, int y, int w, int h, String emptyLabel) {
        left = x;
        top = y;
        width = w;
        height = h;
        updateDimensions(view.getString("RouterDimension"), rows);
        layout = Layout.of(top, height, dimensions.size() > 1);
        originX = view.getDouble("RouterOriginX");
        originZ = view.getDouble("RouterOriginZ");
        if (!initialized && view.contains("RouterOriginX")) {
            fit(rows);
        }
        int mapTop = layout.plotTop();
        int mapHeight = layout.plotHeight();
        graphics.fill(x, y, x + w, y + h, MapCoverage.BACKGROUND);
        graphics.enableScissor(x, mapTop, x + w, mapTop + mapHeight);
        markers.clear();
        boolean anyVisible = false;
        int chosen = selectedIndex();
        if (initialized) {
            MapCoverage.drawGrid(graphics, x, mapTop, w, mapHeight, centerX, centerZ, scale);
            if (chosen >= 0) {
                var row = rows.getCompound(chosen);
                MapCoverage.draw(graphics, row, left, mapTop, width, mapHeight, centerX, centerZ, scale,
                        row.getBoolean("Connectable") ? row.getInt("Color") : 0xFFB4B7AE);
            }
            if (dimension.equals(homeDimension)) {
                drawOrigin(graphics);
            }
            for (int i = rows.size() - 1; i >= 0; i--) {
                CompoundTag row = rows.getCompound(i);
                if (!dimension.equals(row.getString("DeviceDimension"))) {
                    continue;
                }
                anyVisible = true;
                int px = projectX(row.getDouble("X"));
                int py = projectZ(row.getDouble("Z"));
                if (!inPlot(px, py)) {
                    continue;
                }
                graphics.fill(px - 5, py - 5, px + 6, py + 6,
                        i == chosen || row.getBoolean("Connected") ? 0xFFFFF0D4 : MapCoverage.MARKER_BORDER);
                graphics.fill(px - 3, py - 3, px + 4, py + 4, row.getBoolean("Connectable") ? row.getInt("Color") : 0xFF818381);
                markers.add(new Marker(i, px, py, row));
            }
        }
        graphics.disableScissor();
        graphics.fill(x, layout.selectionTop(), x + w, top + height, 0xFF211B17);
        if (chosen >= 0) {
            drawSelection(graphics, font, rows.getCompound(chosen));
        }
        if (!anyVisible) {
            graphics.drawCenteredString(font, key(emptyLabel), x + w / 2, mapTop + mapHeight / 2 - 4, 0xFFE4C6A3);
        }
        if (dimensions.size() > 1) {
            int row = layout.dimensionTop();
            graphics.fill(left + 4, row + 1, left + width - 4, row + 15, 0xFF322821);
            String name = BeaconScreen.dimensionName(dimension).getString();
            graphics.drawCenteredString(font, "‹  " + font.plainSubstrByWidth(name, width - 35) + "  ›",
                    left + width / 2, row + 4, 0xFFECE0C9);
        }
    }

    private void updateDimensions(String origin, ListTag options) {
        if (rows != options || !homeDimension.equals(origin) || dimension.isEmpty()) {
            homeDimension = origin;
            rows = options;
            var levels = new LinkedHashSet<String>();
            levels.add(origin);
            for (int i = 0; i < options.size(); i++) {
                levels.add(options.getCompound(i).getString("DeviceDimension"));
            }
            dimensions = List.copyOf(levels);
            if (dimension.isEmpty() || !dimensions.contains(dimension)) {
                dimension = homeDimension;
                initialized = false;
            }
        }
    }

    private void drawSelection(GuiGraphics graphics, Font font, CompoundTag row) {
        int right = left + width - 4;
        boolean available = row.getBoolean("Connectable");
        int divider = left + width / 2;
        int controlTop = layout.selectionTop();
        graphics.fill(left + 4, controlTop + 2, divider, controlTop + 16, 0xFF261F17);
        graphics.drawString(font, font.plainSubstrByWidth(row.getString("Label"), divider - left - 13),
                left + 8, controlTop + 5, 0xFFECE0C9, false);
        graphics.fill(divider + 1, controlTop + 2, right, controlTop + 16, available ? 0xFF755239 : 0xFF383C38);
        String action = key(available ? "confirm_connect" : "unavailable").getString();
        graphics.drawCenteredString(font, font.plainSubstrByWidth(action, right - divider - 4),
                (divider + right) / 2, controlTop + 5, available ? 0xFFFFD890 : 0xFFB1B3B1);
    }

    private void fit(ListTag rows) {
        boolean anchored = dimension.equals(homeDimension);
        double minX = originX, maxX = originX, minZ = originZ, maxZ = originZ;
        for (int i = 0; i < rows.size(); i++) {
            CompoundTag row = rows.getCompound(i);
            if (!dimension.equals(row.getString("DeviceDimension"))) {
                continue;
            }
            double x = row.getDouble("X"), z = row.getDouble("Z");
            if (!anchored) {
                minX = maxX = x;
                minZ = maxZ = z;
                anchored = true;
            }
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        centerX = dimension.equals(homeDimension) ? originX : (minX + maxX) / 2;
        centerZ = dimension.equals(homeDimension) ? originZ : (minZ + maxZ) / 2;
        double spreadX = Math.max(centerX - minX, maxX - centerX);
        double spreadZ = Math.max(centerZ - minZ, maxZ - centerZ);
        scale = Math.min(3, Math.min((width - 20) / Math.max(1, 2 * spreadX),
                (layout.plotHeight() - 16) / Math.max(1, 2 * spreadZ)));
        initialized = true;
    }

    private void drawOrigin(GuiGraphics graphics) {
        int x = projectX(originX), z = projectZ(originZ);
        if (inPlot(x, z)) {
            graphics.fill(x - 4, z, x + 5, z + 1, MapCoverage.CURSOR);
            graphics.fill(x, z - 4, x + 1, z + 5, MapCoverage.CURSOR);
        }
    }

    void tooltip(GuiGraphics graphics, Font font, int x, int y) {
        Marker marker = at(x, y);
        if (marker == null) {
            return;
        }
        CompoundTag row = marker.data;
        String typeKey = row.getString("Type");
        String type = typeKey.isEmpty() ? "" : Component.translatable(typeKey).getString();
        String name = row.getString("Label");
        var details = new ArrayList<Component>();
        details.add(Component.literal(name.equals(type) || name.isBlank() ? type : name));
        if (!name.equals(type) && !type.isBlank()) {
            details.add(Component.literal(type));
        }
        details.add(Component.literal("X %.0f   Y %.0f   Z %.0f".formatted(row.getDouble("X"), row.getDouble("Y"), row.getDouble("Z"))));
        double coverage = MapCoverage.range(row);
        if (coverage > 0) {
            details.add(key("uplink_coverage").copy().append(MapCoverage.label(coverage,
                    row.getBoolean("Beacon") ? Double.POSITIVE_INFINITY : coverage)));
        }
        details.add(key(row.getBoolean("Connected") ? "router_connected"
                : row.getBoolean("Connectable") ? "choose_on_map" : "unavailable"));
        graphics.renderTooltip(font, details, Optional.empty(), x, y);
    }

    boolean contains(double x, double y) {
        return x >= left && x < left + width && y >= top && y < top + height;
    }

    private boolean inPlot(double x, double y) {
        return x >= left && x < left + width && y >= layout.plotTop() && y < layout.selectionTop();
    }

    void beginDrag() {
        dragging = true;
        dragDistance = 0;
    }

    boolean drag(double dx, double dy) {
        if (!dragging || !initialized) {
            return false;
        }
        dragDistance += Math.abs(dx) + Math.abs(dy);
        if (dragDistance >= 3) {
            centerX -= dx / scale;
            centerZ -= dy / scale;
        }
        return true;
    }

    int release(double x, double y) {
        dragging = false;
        if (dragDistance >= 3) {
            return -1;
        }
        if (dimensions.size() > 1 && x >= left + 4 && x < left + width - 4
                && y >= layout.dimensionTop() + 1 && y < layout.dimensionTop() + 15) {
            int offset = x < left + width / 2d ? -1 : 1;
            dimension = dimensions.get(Math.floorMod(dimensions.indexOf(dimension) + offset, dimensions.size()));
            selected = null;
            initialized = false;
            return -1;
        }
        int chosen = selectedIndex();
        if (chosen >= 0 && x >= left + 4 && x < left + width - 4
                && y >= layout.selectionTop() + 2 && y < layout.selectionTop() + 16) {
            if (x >= left + width / 2 + 1 && rows.getCompound(chosen).getBoolean("Connectable")) {
                Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0f));
                return chosen;
            }
            return -1;
        }
        Marker marker = at(x, y);
        selected = marker != null && marker.data.hasUUID("DeviceId") ? marker.data.getUUID("DeviceId") : null;
        if (selected != null) {
            centerX = marker.data.getDouble("X");
            centerZ = marker.data.getDouble("Z");
        }
        return -1;
    }

    private int selectedIndex() {
        if (selected != null) {
            for (int i = 0; i < rows.size(); i++) {
                CompoundTag row = rows.getCompound(i);
                if (dimension.equals(row.getString("DeviceDimension")) && row.hasUUID("DeviceId") && selected.equals(row.getUUID("DeviceId"))) {
                    return i;
                }
            }
        }
        return -1;
    }

    boolean dragging() {
        return dragging;
    }

    void zoom(double x, double y, double vertical) {
        if (!initialized || vertical == 0 || !inPlot(x, y)) {
            return;
        }
        double next = Math.clamp(scale * (vertical > 0 ? 1.25 : 0.8), 0.000001, 20);
        double ratio = 1 / scale - 1 / next;
        centerX += (x - left - width / 2d) * ratio;
        centerZ += (y - layout.plotTop() - layout.plotHeight() / 2d) * ratio;
        scale = next;
    }

    private int projectX(double x) {
        return left + width / 2 + (int) Math.round((x - centerX) * scale);
    }

    private int projectZ(double z) {
        return layout.plotTop() + layout.plotHeight() / 2 + (int) Math.round((z - centerZ) * scale);
    }

    private Marker at(double x, double y) {
        if (!inPlot(x, y)) {
            return null;
        }
        for (int i = markers.size() - 1; i >= 0; i--) {
            Marker marker = markers.get(i);
            if (Math.abs(marker.x - x) <= 5 && Math.abs(marker.y - y) <= 5) {
                return marker;
            }
        }
        return null;
    }
}
