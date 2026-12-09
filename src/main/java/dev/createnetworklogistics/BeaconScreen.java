package dev.createnetworklogistics;

import static dev.createnetworklogistics.NetworkScreen.key;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

final class BeaconScreen extends AbstractContainerScreen<NetworkMenu> {
    private static final int MAP_X = 9, MAP_Y = 45, MAP_WIDTH = 300, MAP_HEIGHT = 126;
    private static final int DIMENSION_ROWS = 7, ROW_HEIGHT = 18;
    private static final int TEXT = 0xFFF3E1C9, BRASS = 0xFFFFCB87;
    private static final double DEFAULT_ZOOM = 0.65;

    private record Marker(int x, int y, CompoundTag data) {}

    private final List<Marker> markers = new ArrayList<>();
    private EditBox beaconName;
    private Button saveName;
    private Button beamButton;
    private Button dimensionButton;
    private Button recenter;
    private Button zoomOut;
    private Button zoomIn;
    private Button previous;
    private Button next;
    private Button accessButton;
    private Button sharingMode;
    private Button addPlayer;
    private Button joinList;
    private Button removePlayer;
    private EditBox playerId;
    private String selectedPlayer = "";
    private boolean previousAccessPage;
    private String dimension = "";
    private String displayedName;
    private int scroll;
    private int page = -1;
    private int tab = -1;
    private double centerX;
    private double centerZ;
    private double pixelsPerBlock = DEFAULT_ZOOM;
    private boolean dragging;
    private double dragDistance;
    private CompoundTag selectedBeacon;

    BeaconScreen(NetworkMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 318;
        imageHeight = 229;
    }

    @Override
    protected void init() {
        super.init();
        if (menu.mode == NetworkMenu.Mode.BEACON) {
            beaconName = new EditBox(font, leftPos + 9, topPos + 7, 98, 15, key("name"));
            beaconName.setMaxLength(128);
            beaconName.setHint(title);
            addRenderableWidget(beaconName);
            displayedName = null;
            saveName = button(110, 6, 38, "set", this::saveName);
            beamButton = button(152, 6, 83, "hide_beam", () -> send(NetworkMenu.TOGGLE_BEACON_BEAM, 0, ""));
            accessButton = button(239, 6, 70, "access_settings", () -> send(NetworkMenu.ACCESS_PAGE, accessPage() ? 0 : 1, ""));
            sharingMode = button(9, 25, 127, "public_mode", () -> send(NetworkMenu.ACCESS_MODE, 2, ""));
            playerId = new EditBox(font, leftPos + 139, topPos + 26, 78, 14, key("player_id"));
            playerId.setMaxLength(36);
            playerId.setHint(key("player_id"));
            addRenderableWidget(playerId);
            addPlayer = button(220, 25, 43, "add_player", this::addPlayer);
            joinList = button(9, 179, 120, "join_whitelist", () -> send(NetworkMenu.ACCESS_JOIN, 0, ""));
            removePlayer = button(9, 179, 120, "remove_player", this::removePlayer);
        }
        dimensionButton = button(9, 25, 139, "dimensions", () -> send(NetworkMenu.TAB, mapVisible() ? 1 : 0, ""));
        recenter = button(152, 25, 62, "center_map", this::recenter);
        zoomOut = button(218, 25, 21, "zoom_out", () -> zoom(1 / 1.4));
        zoomIn = button(242, 25, 21, "zoom_in", () -> zoom(1.4));
        previous = button(267, 25, 19, "previous", () -> send(NetworkMenu.PAGE, -1, ""));
        next = button(290, 25, 19, "next", () -> send(NetworkMenu.PAGE, 1, ""));
    }

    private Button button(int x, int y, int width, String keySuffix, Runnable action) {
        return addRenderableWidget(Button.builder(key(keySuffix), ignored -> action.run())
                .bounds(leftPos + x, topPos + y, width, 16).build());
    }

    static Component dimensionName(String value) {
        ResourceLocation id = ResourceLocation.tryParse(value);
        if (id != null) {
            String suffix = id.getNamespace() + "." + id.getPath().replace('/', '.');
            for (String prefix : List.of("dimension.", "dimension_type.", "logistics.dimension.")) {
                String candidate = prefix + suffix;
                if (I18n.exists(candidate)) {
                    return Component.translatable(candidate);
                }
            }
        }
        return value.isBlank() ? key("dimensions") : Component.literal(value);
    }

    private void saveName() {
        if (saveName.active) {
            send(NetworkMenu.EDIT, 0, beaconName.getValue());
            setFocused(null);
        }
    }

    private void addPlayer() {
        if (addPlayer.active && !playerId.getValue().isBlank()) {
            send(NetworkMenu.ACCESS_ADD, 0, playerId.getValue());
            setFocused(null);
        }
    }

    private void removePlayer() {
        int selected = selectedPlayerIndex();
        if (selected >= 0 && !rows().getCompound(selected).getBoolean("Owner")) {
            send(NetworkMenu.ACCESS_REMOVE, selected, "");
            selectedPlayer = "";
        }
    }

    private int selectedPlayerIndex() {
        var rows = rows();
        for (int i = 0; !selectedPlayer.isBlank() && i < rows.size(); i++) {
            if (selectedPlayer.equals(rows.getCompound(i).getString("PlayerId"))) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int currentTab = menu.clientView.getInt("Tab");
        int currentPage = menu.clientView.getInt("Page");
        String currentDimension = menu.clientView.getString("Dimension");
        if (previousAccessPage != accessPage()) {
            previousAccessPage = accessPage();
            scroll = 0;
            selectedPlayer = "";
            setFocused(null);
        }
        if (currentTab != tab || currentPage != page) {
            scroll = 0;
            tab = currentTab;
            page = currentPage;
        }
        if (!currentDimension.equals(dimension)) {
            dimension = currentDimension;
            selectedBeacon = null;
            resetCamera();
            if (mapVisible()) {
                updateViewport();
            }
        }
        updateButtons();
        super.render(graphics, mouseX, mouseY, partialTick);
        if (accessPage()) {
            if (inMapBounds(mouseX, mouseY) && dimensionRow(mouseY) < rows().size()) {
                var row = rows().getCompound(dimensionRow(mouseY));
                graphics.renderTooltip(font, Component.literal(row.getString("PlayerId")), mouseX, mouseY);
            }
        } else if (mapVisible()) {
            showMarkerTooltip(graphics, mouseX, mouseY);
        } else if (inMapBounds(mouseX, mouseY)) {
            int index = dimensionRow(mouseY);
            if (index < rows().size()) {
                graphics.renderTooltip(font, dimensionName(rows().getCompound(index).getString("Label")), mouseX, mouseY);
            }
        }
    }

    private void updateButtons() {
        boolean map = mapVisible();
        dimensionButton.visible = !accessPage();
        Component name = map ? dimensionName(dimension) : key("back_to_map");
        dimensionButton.setMessage(Component.literal(font.plainSubstrByWidth(name.getString(), 130)));
        dimensionButton.setTooltip(Tooltip.create(name));
        recenter.visible = map;
        zoomIn.visible = map;
        zoomOut.visible = map;
        previous.active = page > 0;
        next.active = menu.clientView.getBoolean("More");
        if (beaconName != null) {
            boolean editable = menu.clientView.getBoolean("Editable");
            boolean access = accessPage();
            accessButton.setMessage(key(access ? "back" : "access_settings"));
            beaconName.visible = !access && editable;
            saveName.visible = !access && editable;
            beamButton.visible = !access && editable;
            beamButton.setMessage(key(menu.clientView.getBoolean("BeamHidden") ? "show_beam" : "hide_beam"));
            sharingMode.visible = access && editable;
            sharingMode.setMessage(key(menu.clientView.getBoolean("Shared") ? "public_mode" : "whitelist_mode"));
            playerId.visible = access && editable;
            addPlayer.visible = playerId.visible;
            addPlayer.active = !menu.clientView.getBoolean("ResolvingPlayer");
            joinList.visible = access && menu.clientView.getBoolean("CanJoin");
            int selected = access && editable ? selectedPlayerIndex() : -1;
            removePlayer.visible = selected >= 0 && !rows().getCompound(selected).getBoolean("Owner");
            String value = menu.clientView.getString("Name");
            if (!beaconName.isFocused() && !value.equals(displayedName)) {
                displayedName = value;
                beaconName.setValue(value);
            }
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        fill(graphics, 0, 0, imageWidth, imageHeight, 0xFF99704B);
        fill(graphics, 2, 2, imageWidth - 2, imageHeight - 2, 0xFF32271F);
        fill(graphics, 4, 4, imageWidth - 4, 22, 0xFF61432F);
        fill(graphics, MAP_X - 1, MAP_Y - 1, MAP_X + MAP_WIDTH + 1, MAP_Y + MAP_HEIGHT + 1, 0xFF947450);
        fill(graphics, MAP_X, MAP_Y, MAP_X + MAP_WIDTH, MAP_Y + MAP_HEIGHT, 0xFF101918);
        if (accessPage()) {
            drawWhitelist(graphics, mouseX, mouseY);
        } else if (mapVisible()) {
            drawMap(graphics);
        } else {
            drawDimensions(graphics, mouseX, mouseY);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        if (accessPage()) {
            graphics.drawString(font, key("access_settings"), 9, 9, BRASS, false);
            String status = menu.clientView.getString("AccessNotice");
            if (menu.clientView.getBoolean("ResolvingPlayer")) {
                status = "logistics.gui.resolving_player";
            }
            if (!status.isBlank()) {
                graphics.drawString(font, Component.translatable(status), 9, 204, TEXT, false);
            }
            return;
        }
        if (beaconName == null || !beaconName.visible) {
            graphics.drawString(font, font.plainSubstrByWidth(title.getString(), 225), 9, 9, BRASS, false);
        }
        if (mapVisible() && menu.mode == NetworkMenu.Mode.BEACON) {
            boolean online = menu.clientView.getBoolean("Online");
            String status = key(online ? "online" : "offline").getString();
            graphics.drawString(font, status, 248 - font.width(status), 180, online ? NetworkMenu.BEACON_BOTH : TEXT, false);
        }
        if (!mapVisible()) {
            String dim = dimensionName(dimension).getString();
            graphics.drawString(font, font.plainSubstrByWidth(key("current_dimension").getString() + "  " + dim, 222),
                    9, 180, TEXT, false);
            graphics.drawString(font, key("page").copy().append(" " + (page + 1)), 253, 180, TEXT, false);
            return;
        }
        String coordinates = "X %d   Z %d".formatted(Math.round(centerX), Math.round(centerZ));
        graphics.drawString(font, coordinates, 9, 180, BRASS, false);
        graphics.drawString(font, key("map_north"), 289, 180, TEXT, false);
        legend(graphics, 9, 197, NetworkMenu.BEACON_SELF, "beacon_self");
        legend(graphics, 111, 197, NetworkMenu.BEACON_BOTH, "beacon_both");
        legend(graphics, 213, 197, NetworkMenu.BEACON_SEND, "beacon_send");
        legend(graphics, 9, 212, NetworkMenu.BEACON_RECEIVE, "beacon_receive");
        legend(graphics, 111, 212, NetworkMenu.BEACON_ISOLATED, "beacon_isolated");
        legend(graphics, 213, 212, NetworkMenu.BEACON_OFFLINE, "offline");
    }

    private void legend(GuiGraphics graphics, int x, int y, int color, String label) {
        graphics.fill(x, y + 1, x + 6, y + 7, color);
        graphics.drawString(font, font.plainSubstrByWidth(key(label).getString(), 85), x + 9, y, TEXT, false);
    }

    private void drawMap(GuiGraphics graphics) {
        int left = leftPos + MAP_X;
        int top = topPos + MAP_Y;
        markers.clear();
        graphics.enableScissor(left, top, left + MAP_WIDTH, top + MAP_HEIGHT);
        MapCoverage.drawGrid(graphics, left, top, MAP_WIDTH, MAP_HEIGHT, centerX, centerZ, pixelsPerBlock);
        ListTag rows = rows();
        if (selectedBeacon != null) {
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.getCompound(i);
                if (row.hasUUID("DeviceId") && selectedBeacon.getUUID("DeviceId").equals(row.getUUID("DeviceId"))) {
                    selectedBeacon = row;
                    break;
                }
            }
            MapCoverage.draw(graphics, selectedBeacon, left, top, MAP_WIDTH, MAP_HEIGHT, centerX, centerZ, pixelsPerBlock,
                    selectedBeacon.getInt("Color"));
        }
        for (int i = rows.size() - 1; i >= 0; i--) {
            var row = rows.getCompound(i);
            double xOffset = (row.getDouble("X") - centerX) * pixelsPerBlock;
            double yOffset = (row.getDouble("Z") - centerZ) * pixelsPerBlock;
            if (Math.abs(xOffset) >= MAP_WIDTH / 2d || Math.abs(yOffset) >= MAP_HEIGHT / 2d) {
                continue;
            }
            int x = left + MAP_WIDTH / 2 + (int) Math.round(xOffset);
            int y = top + MAP_HEIGHT / 2 + (int) Math.round(yOffset);
            marker(graphics, x, y, row.getInt("Color"), row.getLong("Count") > 0);
            markers.add(new Marker(x, y, row));
        }
        graphics.disableScissor();
        if (selectedBeacon != null && MapCoverage.range(selectedBeacon) > 0) {
            Component coverage = key("signal_coverage").copy().append(MapCoverage.label(MapCoverage.range(selectedBeacon), Double.POSITIVE_INFINITY));
            graphics.fill(left + 3, top + 3, left + 11 + font.width(coverage), top + 16, 0xDD101918);
            graphics.drawString(font, coverage, left + 7, top + 5, TEXT, false);
        }
        if (rows.isEmpty()) {
            graphics.drawCenteredString(font, key("no_beacons"), left + MAP_WIDTH / 2, top + 59, TEXT);
        }
    }

    private static void marker(GuiGraphics graphics, int x, int y, int color, boolean online) {
        int radius = color == NetworkMenu.BEACON_SELF ? 4 : 3;
        graphics.fill(x - radius - 1, y - radius - 1, x + radius + 2, y + radius + 2, 0xFF101615);
        graphics.fill(x - radius, y - radius, x + radius + 1, y + radius + 1, color);
        if (!online) {
            graphics.fill(x - radius + 1, y - radius + 1, x + radius, y + radius, 0xFF101615);
        }
    }

    private void drawDimensions(GuiGraphics graphics, int mouseX, int mouseY) {
        int hovered = inMapBounds(mouseX, mouseY) ? dimensionRow(mouseY) : -1;
        ListTag rows = rows();
        scroll = Math.clamp(scroll, 0, Math.max(0, rows.size() - DIMENSION_ROWS));
        for (int i = scroll; i < Math.min(rows.size(), scroll + DIMENSION_ROWS); i++) {
            String id = rows.getCompound(i).getString("Label");
            int y = MAP_Y + (i - scroll) * ROW_HEIGHT;
            if (i == hovered || id.equals(dimension)) {
                fill(graphics, MAP_X, y, MAP_X + MAP_WIDTH, y + ROW_HEIGHT, i == hovered ? 0xFF53402E : 0xFF32443B);
            }
            String name = dimensionName(id).getString();
            graphics.drawString(font, font.plainSubstrByWidth(name, MAP_WIDTH - 16), leftPos + MAP_X + 8,
                    topPos + y + 5, id.equals(dimension) ? BRASS : TEXT, false);
        }
    }

    private void drawWhitelist(GuiGraphics graphics, int mouseX, int mouseY) {
        ListTag rows = rows();
        scroll = Math.clamp(scroll, 0, Math.max(0, rows.size() - DIMENSION_ROWS));
        int hovered = inMapBounds(mouseX, mouseY) ? dimensionRow(mouseY) : -1;
        if (rows.isEmpty()) {
            String label = menu.clientView.getBoolean("Editable") ? "empty_whitelist"
                    : menu.clientView.getBoolean("Listed") ? "you_are_listed" : "join_hint";
            graphics.drawCenteredString(font, key(label), leftPos + MAP_X + MAP_WIDTH / 2, topPos + MAP_Y + 57, TEXT);
        }
        for (int i = scroll; i < Math.min(rows.size(), scroll + DIMENSION_ROWS); i++) {
            var row = rows.getCompound(i);
            int y = MAP_Y + (i - scroll) * ROW_HEIGHT;
            if (i == hovered || selectedPlayer.equals(row.getString("PlayerId"))) {
                fill(graphics, MAP_X, y, MAP_X + MAP_WIDTH, y + ROW_HEIGHT, 0xFF53402E);
            }
            int nameWidth = MAP_WIDTH - (row.getBoolean("Owner") ? 66 : 16);
            graphics.drawString(font, font.plainSubstrByWidth(row.getString("Label"), nameWidth),
                    leftPos + MAP_X + 8, topPos + y + 5, TEXT, false);
            if (row.getBoolean("Owner")) {
                graphics.drawString(font, key("owner"), leftPos + MAP_X + MAP_WIDTH - 51, topPos + y + 5, BRASS, false);
            }
        }
    }

    private void showMarkerTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        if (!inMapBounds(mouseX, mouseY)) {
            return;
        }
        for (int i = markers.size() - 1; i >= 0; i--) {
            Marker marker = markers.get(i);
            if (Math.abs(marker.x - mouseX) > 5 || Math.abs(marker.y - mouseY) > 5) {
                continue;
            }
            CompoundTag row = marker.data;
            String state = switch (row.getInt("Color")) {
                case NetworkMenu.BEACON_SELF -> "beacon_self";
                case NetworkMenu.BEACON_BOTH -> "beacon_both";
                case NetworkMenu.BEACON_SEND -> "beacon_send";
                case NetworkMenu.BEACON_RECEIVE -> "beacon_receive";
                case NetworkMenu.BEACON_OFFLINE -> "offline";
                default -> "beacon_isolated";
            };
            String position = "X %.0f   Y %.0f   Z %.0f".formatted(row.getDouble("X"), row.getDouble("Y"), row.getDouble("Z"));
            var tooltip = new ArrayList<>(List.of(Component.literal(row.getString("Label")), key(state), Component.literal(position)));
            double coverage = MapCoverage.range(row);
            if (coverage > 0) {
                tooltip.add(key("signal_coverage").copy().append(MapCoverage.label(coverage, Double.POSITIVE_INFINITY)));
            }
            graphics.renderTooltip(font, tooltip, Optional.empty(), mouseX, mouseY);
            return;
        }
    }

    private void resetCamera() {
        ListTag rows = rows();
        var focus = rows.isEmpty() || !mapVisible() ? new CompoundTag() : rows.getCompound(0);
        centerX = menu.clientView.contains("OriginX") ? menu.clientView.getDouble("OriginX") : focus.getDouble("X");
        centerZ = menu.clientView.contains("OriginZ") ? menu.clientView.getDouble("OriginZ") : focus.getDouble("Z");
        pixelsPerBlock = DEFAULT_ZOOM;
    }

    private void recenter() {
        resetCamera();
        updateViewport();
    }

    private void zoom(double scale) {
        pixelsPerBlock = Math.clamp(pixelsPerBlock * scale, 0.02, 10);
        updateViewport();
    }

    private void updateViewport() {
        send(NetworkMenu.VIEWPORT, 0, String.format(Locale.ROOT, "%.3f,%.3f,%.3f,%.3f", centerX, centerZ,
                MAP_WIDTH / (2 * pixelsPerBlock) + 16, MAP_HEIGHT / (2 * pixelsPerBlock) + 16));
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (beaconName != null && beaconName.isFocused()) {
            if (beaconName.mouseClicked(x, y, button) || saveName.mouseClicked(x, y, button)) {
                return true;
            }
            beaconName.setValue(menu.clientView.getString("Name"));
            setFocused(null);
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && inMapBounds(x, y)) {
            if (accessPage()) {
                if (dimensionRow(y) < rows().size()) {
                    selectedPlayer = rows().getCompound(dimensionRow(y)).getString("PlayerId");
                    setFocused(null);
                }
            } else if (mapVisible()) {
                dragging = true;
                dragDistance = 0;
            } else if (dimensionRow(y) < rows().size()) {
                send(NetworkMenu.ROW, dimensionRow(y), "");
            }
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging) {
            dragDistance += Math.abs(dx) + Math.abs(dy);
            if (dragDistance >= 3) {
                centerX = Math.clamp(centerX - dx / pixelsPerBlock, -30_000_000, 30_000_000);
                centerZ = Math.clamp(centerZ - dy / pixelsPerBlock, -30_000_000, 30_000_000);
            }
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (dragging) {
            dragging = false;
            if (dragDistance >= 3) {
                updateViewport();
            } else if (inMapBounds(x, y)) {
                selectedBeacon = null;
                for (int i = markers.size() - 1; i >= 0; i--) {
                    Marker marker = markers.get(i);
                    if (Math.abs(marker.x - x) <= 5 && Math.abs(marker.y - y) <= 5 && marker.data.hasUUID("DeviceId")) {
                        selectedBeacon = marker.data;
                        centerX = selectedBeacon.getDouble("X");
                        centerZ = selectedBeacon.getDouble("Z");
                        updateViewport();
                        break;
                    }
                }
            }
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (inMapBounds(x, y) && vertical != 0) {
            if (mapVisible()) {
                zoom(vertical > 0 ? 1.25 : 0.8);
            } else {
                scroll = Math.clamp(scroll - (int) Math.signum(vertical), 0, Math.max(0, rows().size() - DIMENSION_ROWS));
            }
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (playerId != null && playerId.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                addPlayer();
            } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                setFocused(null);
            } else {
                playerId.keyPressed(keyCode, scanCode, modifiers);
            }
            return true;
        }
        if (beaconName == null || !beaconName.isFocused()) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            saveName();
        } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            beaconName.setValue(menu.clientView.getString("Name"));
            setFocused(null);
        } else {
            beaconName.keyPressed(keyCode, scanCode, modifiers);
        }
        return true;
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (playerId != null && playerId.isFocused()) {
            playerId.charTyped(character, modifiers);
            return true;
        }
        if (beaconName != null && beaconName.isFocused()) {
            beaconName.charTyped(character, modifiers);
            return true;
        }
        return super.charTyped(character, modifiers);
    }

    private boolean inMapBounds(double x, double y) {
        return x >= leftPos + MAP_X && x < leftPos + MAP_X + MAP_WIDTH
                && y >= topPos + MAP_Y && y < topPos + MAP_Y + MAP_HEIGHT;
    }

    private int dimensionRow(double y) {
        return scroll + (int) ((y - topPos - MAP_Y) / ROW_HEIGHT);
    }

    private boolean mapVisible() {
        return !accessPage() && menu.clientView.getInt("Tab") == 0;
    }

    private boolean accessPage() {
        return menu.clientView.getBoolean("AccessPage");
    }

    private ListTag rows() {
        return menu.clientView.getList("Rows", Tag.TAG_COMPOUND);
    }

    private void fill(GuiGraphics graphics, int x, int y, int right, int bottom, int color) {
        graphics.fill(leftPos + x, topPos + y, leftPos + right, topPos + bottom, color);
    }

    private void send(int action, int row, String value) {
        PacketDistributor.sendToServer(new NetworkPackets.Command(menu.containerId, action, row,
                menu.clientView.getInt("Revision"), value));
    }
}
