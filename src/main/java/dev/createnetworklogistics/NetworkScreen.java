package dev.createnetworklogistics;

import com.simibubi.create.foundation.gui.AllGuiTextures;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

final class NetworkScreen extends AbstractContainerScreen<NetworkMenu> {
    private static final int PANEL = 0xFF1F2628;
    private static final int BORDER = 0xFF687071;
    private static final int ACCENT = 0xFFFFC77A;
    private static final int TEXT = 0xFFE9EDE9;
    private static final int LIST_X = 116;
    private static final int LIST_Y = 40;
    private static final int LIST_W = 193;
    private static final int LIST_H = 88;
    private static final int ROW_H = 17;
    private static final int STOCK_X = 131;
    private static final int STOCK_Y = 47;
    private final StockGrid stock = new StockGrid();
    private final RouterMap routerMap = new RouterMap();
    private EditBox input;
    private Button apply;
    private EditBox serverName;
    private Button saveName;
    private Button bindRouter;
    private Button itemTab;
    private Button fluidTab;
    private Button beaconUplink;
    private Button bufferTab;
    private Button previousPage;
    private Button nextPage;
    private Button sharing;
    private Button organize;
    private Button accessBack;
    private Button sharingMode;
    private Button joinList;
    private Button deletePlayer;
    private EditBox playerId;
    private String selectedPlayer = "";
    private Button addPlayer;
    private String storedName;
    private int scroll;
    private int lastTab = -1;
    private boolean lastAccessPage;
    private int lastPage = -1;
    private record SupplyLimit(EditBox field, Button save, String key, String setting, String supports, int kind, int y) {}
    private final List<SupplyLimit> supplyLimits = new ArrayList<>(2);

    NetworkScreen(NetworkMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 318;
        imageHeight = 229;
    }

    @Override
    protected void init() {
        super.init();
        if (menu.mode.hasAccessSettings()) {
            initManagedDevice();
            return;
        }
        button(8, 41, 99, "inventory", () -> send(NetworkMenu.TAB, 0, ""));
        button(116, 133, 24, "previous", () -> send(NetworkMenu.PAGE, -1, ""));
        button(284, 133, 25, "next", () -> send(NetworkMenu.PAGE, 1, ""));
        button(8, 200, 99, "sharing", () -> send(NetworkMenu.TOGGLE, 0, ""));
        input = new EditBox(font, leftPos + 116, topPos + 162, 124, 15, key("search"));
        input.setMaxLength(128);
        input.setHint(key("search"));
        addRenderableWidget(input);
        apply = button(243, 161, 50, "search", this::applyText);
    }

    private void initManagedDevice() {
        boolean router = menu.mode == NetworkMenu.Mode.ROUTER;
        supplyLimits.clear();
        storedName = null;
        serverName = new EditBox(font, leftPos + 9, topPos + 7, 151, 15, key("name"));
        serverName.setMaxLength(128);
        addRenderableWidget(serverName);
        saveName = button(164, 6, 50, "set", this::applyDeviceName);
        bindRouter = button(224, 6, 84, router ? "uplink" : "router", this::toggleRouterList);
        itemTab = button(9, 41, 98, router ? "parent_lan" : "stock_status", () -> send(NetworkMenu.TAB, 0, ""));
        fluidTab = button(9, 61, 98, router ? "own_lan" : "fluids", () -> send(NetworkMenu.TAB, 2, ""));
        if (router) {
            beaconUplink = button(9, 81, 98, "beacon_uplink", () -> send(NetworkMenu.TAB, 3, ""));
            bufferTab = button(9, 101, 98, "router_buffer", () -> send(NetworkMenu.TAB, NetworkMenu.ROUTER_BUFFER_TAB, ""));
        }
        input = new EditBox(font, leftPos + 116, topPos + 24, 136, 14, key("search"));
        input.setMaxLength(128);
        input.setHint(key("search"));
        addRenderableWidget(input);
        apply = button(256, 23, 52, "search", this::applyText);
        sharing = button(9, 202, 98, "access_settings", () -> send(NetworkMenu.ACCESS_PAGE, 1, ""));
        previousPage = button(252, 202, 26, "previous", () -> send(NetworkMenu.PAGE, -1, ""));
        nextPage = button(282, 202, 26, "next", () -> send(NetworkMenu.PAGE, 1, ""));
        accessBack = button(224, 6, 84, "back", () -> send(NetworkMenu.ACCESS_PAGE, 0, ""));
        sharingMode = button(9, 41, 98, "public_mode", () -> send(NetworkMenu.ACCESS_MODE, 2, ""));
        joinList = button(9, 61, 98, "join_whitelist", () -> send(NetworkMenu.ACCESS_JOIN, 0, ""));
        deletePlayer = button(9, 166, 98, "remove_player", this::deletePlayer);
        playerId = new EditBox(font, leftPos + 116, topPos + 24, 136, 14, key("player_id"));
        playerId.setHint(key("player_id"));
        playerId.setMaxLength(36);
        addRenderableWidget(playerId);
        addPlayer = button(256, 23, 52, "add_player", this::applyPlayerId);
        if (!router) {
            organize = button(9, 173, 98, "organize_storage", () -> send(NetworkMenu.ORGANIZE_STORAGE, 0, ""));
            organize.setTooltip(Tooltip.create(key("organize_storage_help")));
            addSupplyLimit("infinite_item_limit", "InfiniteItemLimit", "SupportsItems", 0, 154);
            addSupplyLimit("infinite_fluid_limit", "InfiniteFluidLimit", "SupportsFluids", 1, 176);
        }
        updateManagedWidgets(menu.clientView.getInt("Tab"));
    }

    private void addSupplyLimit(String key, String setting, String supports, int kind, int y) {
        EditBox field = new EditBox(font, leftPos + 208, topPos + y, 48, 14, key(key));
        field.setMaxLength(10);
        field.setFilter(value -> value.chars().allMatch(c -> c >= '0' && c <= '9'));
        field.setTooltip(Tooltip.create(key("infinite_limit_help")));
        addRenderableWidget(field);
        Button save = button(260, y - 1, 48, "set", () -> saveSupplyLimit(kind, field));
        save.setTooltip(Tooltip.create(key("infinite_limit_help")));
        supplyLimits.add(new SupplyLimit(field, save, key, setting, supports, kind, y));
    }

    private void saveSupplyLimit(int kind, EditBox field) {
        send(NetworkMenu.SET_SUPPLY_LIMIT, kind, field.getValue().isEmpty() ? "0" : field.getValue());
        setFocused(null);
    }

    private void toggleRouterList() {
        int mainTab = menu.mode == NetworkMenu.Mode.ROUTER ? 2 : 0;
        send(NetworkMenu.TAB, menu.clientView.getInt("Tab") == 1 ? mainTab : 1, "");
    }

    private void applyDeviceName() {
        if (saveName.active) {
            send(NetworkMenu.EDIT, 0, serverName.getValue());
            setFocused(null);
        }
    }

    private void applyPlayerId() {
        if (addPlayer.active && !playerId.getValue().isBlank()) {
            send(NetworkMenu.ACCESS_ADD, 0, playerId.getValue());
            setFocused(null);
        }
    }

    private void deletePlayer() {
        int index = selectedPlayerIndex();
        if (index >= 0 && !rows().getCompound(index).getBoolean("Owner")) {
            send(NetworkMenu.ACCESS_REMOVE, index, "");
            selectedPlayer = "";
        }
    }

    private int selectedPlayerIndex() {
        ListTag rows = rows();
        for (int i = 0; !selectedPlayer.isBlank() && i < rows.size(); i++) {
            if (selectedPlayer.equals(rows.getCompound(i).getString("PlayerId"))) {
                return i;
            }
        }
        return -1;
    }

    private void applyText() {
        send(NetworkMenu.FILTER, 0, input.getValue());
        setFocused(null);
    }

    private Button button(int x, int y, int width, String key, Runnable action) {
        return addRenderableWidget(Button.builder(key(key), ignored -> action.run())
                .bounds(leftPos + x, topPos + y, width, 16).build());
    }

    static Component key(String key) {
        return Component.translatable("logistics.gui." + key);
    }

    private void send(int action, int row, String value) {
        PacketDistributor.sendToServer(new NetworkPackets.Command(menu.containerId, action, row,
                menu.clientView.getInt("Revision"), value));
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        if (brassFrame()) {
            graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xFF906A45);
            graphics.fill(leftPos + 2, topPos + 2, leftPos + imageWidth - 2, topPos + imageHeight - 2, 0xFF332820);
            graphics.fill(leftPos + 4, topPos + 4, leftPos + imageWidth - 4, topPos + 23, 0xFF715039);
            int statusY = menu.mode == NetworkMenu.Mode.ROUTER ? 124 : 86;
            graphics.fill(leftPos + 8, topPos + statusY, leftPos + 108, topPos + statusY + 69, 0xFF201B18);
            graphics.fill(leftPos + 114, topPos + 39, leftPos + 310, topPos + 194, 0xFF654C37);
            graphics.fill(leftPos + LIST_X, topPos + LIST_Y, leftPos + LIST_X + LIST_W, topPos + LIST_Y + listHeight(), 0xFF211B17);
        } else {
            graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, BORDER);
            graphics.fill(leftPos + 1, topPos + 1, leftPos + imageWidth - 1, topPos + imageHeight - 1, PANEL);
            graphics.fill(leftPos + 7, topPos + 19, leftPos + imageWidth - 7, topPos + 20, ACCENT);
        }
        if (stockVisible()) {
            stock.render(graphics, font, rows(), leftPos + STOCK_X, topPos + STOCK_Y, stockIndex(mouseX, mouseY));
            if (rows().isEmpty()) {
                graphics.drawCenteredString(font, key(routerBufferVisible() ? "router_buffer_empty" : "empty_stock"),
                        leftPos + STOCK_X + StockGrid.WIDTH / 2,
                        topPos + STOCK_Y + StockGrid.HEIGHT + 8, TEXT);
            }
        } else if (routerMapVisible()) {
            routerMap.render(graphics, font, menu.clientView, rows(), leftPos + LIST_X, topPos + LIST_Y, LIST_W, listHeight(),
                    lastTab == 3 ? "no_beacons" : "no_routers");
        } else {
            drawList(graphics, mouseX, mouseY);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        if (menu.mode.hasAccessSettings()) {
            if (accessPage()) {
                renderAccessLabels(graphics);
            } else {
                renderDeviceLabels(graphics);
            }
        } else {
            graphics.drawString(font, title, 8, 7, ACCENT, false);
            String router = menu.clientView.getString("Router");
            String target = menu.clientView.getString("Target");
            graphics.drawString(font, font.plainSubstrByWidth(router, 99), 8, 23, TEXT, false);
            graphics.drawString(font, font.plainSubstrByWidth(target, 99), 8, 146, TEXT, false);
        }
    }

    private void renderDeviceLabels(GuiGraphics graphics) {
        int offset = menu.mode == NetworkMenu.Mode.ROUTER ? 38 : 0;
        boolean online = menu.clientView.getBoolean("Online");
        boolean overstress = menu.clientView.getBoolean("Overstress");
        var indicator = online ? AllGuiTextures.INDICATOR_GREEN : overstress ? AllGuiTextures.INDICATOR_RED
                : AllGuiTextures.INDICATOR_YELLOW;
        int indicatorX = 13;
        int statusY = 93 + offset;
        int statusX = indicatorX + indicator.getWidth() + 4;
        indicator.render(graphics, indicatorX, statusY + (font.lineHeight - indicator.getHeight()) / 2);
        String status = key(online ? "online" : overstress ? "overstress" : "offline").getString();
        graphics.drawString(font, font.plainSubstrByWidth(status, 103 - statusX), statusX, statusY, TEXT, false);
        graphics.drawString(font, Math.round(menu.clientView.getFloat("RPM")) + " RPM", 13, 108 + offset, ACCENT, false);
        graphics.drawString(font, key(menu.mode == NetworkMenu.Mode.ROUTER ? "uplink" : "router"), 13, 125 + offset, 0xFFDAB999, false);
        String router = menu.clientView.getString("Router");
        boolean connected = menu.clientView.getBoolean("NetworkConnected");
        String label = connected ? router : key("network_disconnected").getString();
        graphics.drawString(font, font.plainSubstrByWidth(label, 88), 13, 137 + offset, connected ? TEXT : 0xFFFF7777, false);
        if (menu.mode == NetworkMenu.Mode.SERVER && lastTab == 0) {
            drawSlots(graphics, "item_slots_short", "Item", 149);
            drawSlots(graphics, "fluid_slots_short", "Fluid", 160);
            String result = menu.clientView.getString("OrganizeNotice");
            if (!result.isBlank()) {
                graphics.drawString(font, font.plainSubstrByWidth(key(result).getString(), 96), 10, 191, ACCENT, false);
            }
        }
        graphics.drawString(font, key("page").copy().append(" " + (menu.clientView.getInt("Page") + 1)), 117, 207, TEXT, false);
        for (SupplyLimit limit : supplyLimits) {
            if (limit.field.visible) {
                graphics.drawString(font, key(limit.key), LIST_X, limit.y + 3, TEXT, false);
            }
        }
        if (routerBufferVisible()) {
            int used = menu.clientView.getInt("BufferUsed");
            int capacity = menu.clientView.getInt("BufferCapacity");
            boolean full = capacity > 0 && used >= capacity;
            graphics.drawString(font, Component.translatable(full ? "logistics.gui.router_buffer_full" : "logistics.gui.router_buffer_used",
                    used, capacity), STOCK_X, 160, full ? 0xFFFF7777 : TEXT, false);
            if (full) {
                graphics.drawString(font, key("router_buffer_take"), STOCK_X, 174, TEXT, false);
            }
        }
    }

    private void drawSlots(GuiGraphics graphics, String label, String kind, int y) {
        if (menu.clientView.contains(kind + "Slots", Tag.TAG_LONG)) {
            String slots = Component.translatable("logistics.gui." + label,
                    StockGrid.formatCount(menu.clientView.getLong("Empty" + kind + "Slots")),
                    StockGrid.formatCount(menu.clientView.getLong(kind + "Slots"))).getString();
            graphics.drawString(font, font.plainSubstrByWidth(slots, 93), 13, y, TEXT, false);
        }
    }

    private void renderAccessLabels(GuiGraphics graphics) {
        graphics.drawString(font, key("access_settings"), 9, 9, ACCENT, false);
        if (!menu.clientView.getBoolean("Editable")) {
            graphics.drawString(font, key(menu.clientView.getBoolean("Shared") ? "public_mode" : "whitelist_mode"),
                    9, 43, TEXT, false);
        }
        String notice = menu.clientView.getString("AccessNotice");
        if (menu.clientView.getBoolean("ResolvingPlayer")) {
            notice = "logistics.gui.resolving_player";
        }
        if (!notice.isBlank()) {
            graphics.drawString(font, Component.translatable(notice), 9, 207,
                    notice.equals("logistics.gui.player_not_found") ? 0xFFFF7777 : ACCENT, false);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int tab = menu.clientView.getInt("Tab");
        if (tab != lastTab || accessPage() != lastAccessPage) {
            scroll = 0;
            routerMap.reset();
            lastTab = tab;
            lastAccessPage = accessPage();
            selectedPlayer = "";
            if (brassFrame()) {
                input.setValue("");
                setFocused(null);
            }
        }
        int page = menu.clientView.getInt("Page");
        if (lastPage != page) {
            scroll = 0;
            routerMap.reset();
            lastPage = page;
        }
        if (menu.mode.hasAccessSettings()) {
            updateManagedWidgets(tab);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
        if (accessPage() && inList(mouseX, mouseY)) {
            int row = listRow(mouseY);
            if (row < rows().size()) {
                graphics.renderTooltip(font, Component.literal(rows().getCompound(row).getString("PlayerId")), mouseX, mouseY);
            }
        }
        if (stockVisible()) {
            stock.tooltip(graphics, font, stockIndex(mouseX, mouseY), mouseX, mouseY);
        } else if (routerMapVisible()) {
            routerMap.tooltip(graphics, font, mouseX, mouseY);
        }
    }

    private void updateManagedWidgets(int tab) {
        boolean editable = menu.clientView.getBoolean("Editable");
        boolean access = accessPage();
        boolean shared = menu.clientView.getBoolean("Shared");
        boolean router = menu.mode == NetworkMenu.Mode.ROUTER;
        setVisible(!access, serverName, saveName, bindRouter, input, apply, sharing);
        setVisible(access, accessBack);
        setVisible(access && editable, sharingMode, playerId, addPlayer);
        joinList.visible = access && menu.clientView.getBoolean("CanJoin");
        int selected = access && editable ? selectedPlayerIndex() : -1;
        deletePlayer.visible = selected >= 0 && !rows().getCompound(selected).getBoolean("Owner");
        sharingMode.setMessage(key(shared ? "public_mode" : "whitelist_mode"));
        addPlayer.active = editable && !menu.clientView.getBoolean("ResolvingPlayer");
        String name = menu.clientView.getString("Name");
        if (!serverName.isFocused() && !name.equals(storedName)) {
            serverName.setValue(name);
            storedName = name;
        }
        String blockName = menu.clientView.getString("BlockName");
        serverName.setHint(blockName.isEmpty() ? title : Component.translatable(blockName));
        serverName.setEditable(editable);
        serverName.active = editable;
        saveName.active = editable;
        bindRouter.active = editable;
        String configure = router ? "uplink" : "router";
        bindRouter.setMessage(key(tab == 1 ? "back" : configure));
        itemTab.visible = !access;
        itemTab.active = tab != 0;
        fluidTab.visible = !access && router;
        fluidTab.active = tab != 2;
        for (SupplyLimit limit : supplyLimits) {
            boolean visible = !access && tab == 0 && menu.clientView.getBoolean(limit.supports);
            setVisible(visible, limit.field, limit.save);
            limit.field.setEditable(editable);
            limit.field.active = editable;
            limit.save.active = editable;
            String saved = Integer.toString(menu.clientView.getInt(limit.setting));
            if (!limit.field.isFocused() && !saved.equals(limit.field.getValue())) {
                limit.field.setValue(saved);
            }
        }
        if (beaconUplink != null) {
            beaconUplink.visible = !access;
            beaconUplink.active = editable && tab != 3;
            bufferTab.visible = !access;
            bufferTab.active = tab != NetworkMenu.ROUTER_BUFFER_TAB;
        }
        if (organize != null) {
            organize.visible = !access && tab == 0;
            organize.active = menu.clientView.getBoolean("CanOrganize");
        }
        previousPage.active = menu.clientView.getInt("Page") > 0;
        nextPage.active = menu.clientView.getBoolean("More");
    }

    private static void setVisible(boolean visible, AbstractWidget... widgets) {
        for (AbstractWidget widget : widgets) {
            widget.visible = visible;
        }
    }

    private boolean accessPage() {
        return menu.clientView.getBoolean("AccessPage");
    }

    private ListTag rows() {
        return menu.clientView.getList("Rows", Tag.TAG_COMPOUND);
    }

    private void drawList(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = leftPos + LIST_X;
        int y = topPos + LIST_Y;
        boolean managed = brassFrame();
        graphics.fill(x, y, x + LIST_W, y + listHeight(), managed ? 0xFF211B17 : 0xFF11191B);
        ListTag rows = rows();
        if (managed && rows.isEmpty()) {
            graphics.drawCenteredString(font, emptyListLabel(),
                    x + LIST_W / 2, y + 67, 0xFFDAB999);
        }
        scroll = Math.clamp(scroll, 0, Math.max(0, rows.size() - visibleRows()));
        for (int i = scroll; i < Math.min(rows.size(), scroll + visibleRows()); i++) {
            var row = rows.getCompound(i);
            int rowY = y + (i - scroll) * ROW_H;
            boolean hovered = mouseX >= x && mouseX < x + LIST_W && mouseY >= rowY && mouseY < rowY + ROW_H;
            if (accessPage() && !selectedPlayer.isBlank() && selectedPlayer.equals(row.getString("PlayerId"))) {
                graphics.fill(x + 1, rowY, x + LIST_W - 1, rowY + ROW_H, 0xFF6F5337);
            } else if (hovered) {
                graphics.fill(x + 1, rowY, x + LIST_W - 1, rowY + ROW_H, managed ? 0xFF5C4330 : 0xFF344043);
            } else if (managed && i % 2 == 0) {
                graphics.fill(x + 1, rowY, x + LIST_W - 1, rowY + ROW_H, 0xFF2E241C);
            }
            String label = row.getString("Label");
            int labelX = x + 3;
            if (row.contains("Stack") && minecraft != null && minecraft.level != null) {
                ItemStack stack = ItemStack.parseOptional(minecraft.level.registryAccess(), row.getCompound("Stack"));
                graphics.renderItem(stack, x + 1, rowY);
                labelX += 17;
            }
            String amount = row.getLong("Count") > 0 ? Long.toString(row.getLong("Count")) + (row.contains("Fluid") ? " mB" : "") : "";
            if (accessPage()) {
                amount = row.getBoolean("Owner") ? key("owner").getString() : "";
            }
            int amountWidth = font.width(amount);
            graphics.drawString(font, font.plainSubstrByWidth(label, x + LIST_W - amountWidth - labelX - 6),
                    labelX, rowY + 5, TEXT, false);
            if (!amount.isEmpty()) {
                graphics.drawString(font, amount, x + LIST_W - amountWidth - 3, rowY + 5, ACCENT, false);
            }
        }
    }

    private Component emptyListLabel() {
        if (accessPage()) {
            if (menu.clientView.getBoolean("Editable")) {
                return key("empty_whitelist");
            }
            return key(menu.clientView.getBoolean("Listed") ? "you_are_listed" : "join_hint");
        }
        if (menu.clientView.getInt("Tab") == 1) {
            return key("no_routers");
        }
        if (menu.mode == NetworkMenu.Mode.ROUTER && lastTab == 3) {
            return key("no_beacons");
        }
        return key(menu.mode == NetworkMenu.Mode.ROUTER ? "empty_lan" : "empty_stock");
    }

    private boolean brassFrame() {
        return menu.mode.hasAccessSettings();
    }

    private int visibleRows() {
        return brassFrame() ? 9 : 5;
    }

    private int listHeight() {
        return brassFrame() ? visibleRows() * ROW_H : LIST_H;
    }

    private boolean inList(double x, double y) {
        return !stockVisible() && !routerMapVisible() && x >= leftPos + LIST_X && x < leftPos + LIST_X + LIST_W
                && y >= topPos + LIST_Y && y < topPos + LIST_Y + listHeight();
    }

    private int listRow(double y) {
        return scroll + (int) ((y - topPos - LIST_Y) / ROW_H);
    }

    private boolean stockVisible() {
        return menu.mode == NetworkMenu.Mode.SERVER && lastTab == 0 && !accessPage() || routerBufferVisible();
    }

    private boolean routerBufferVisible() {
        return menu.mode == NetworkMenu.Mode.ROUTER && lastTab == NetworkMenu.ROUTER_BUFFER_TAB && !accessPage();
    }

    private int stockIndex(double x, double y) {
        return StockGrid.cellAt(leftPos + STOCK_X, topPos + STOCK_Y, x, y);
    }

    private boolean routerMapVisible() {
        return !accessPage() && (lastTab == 1 && menu.mode != NetworkMenu.Mode.PORT
                || lastTab == 3 && menu.mode == NetworkMenu.Mode.ROUTER);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (exclusiveEditor() != null) {
            return true;
        }
        if (routerMapVisible() && routerMap.contains(x, y)) {
            routerMap.zoom(x, y, vertical);
            return true;
        }
        if (stockVisible() && stockIndex(x, y) >= 0 && vertical != 0) {
            if (vertical > 0 ? previousPage.active : nextPage.active) {
                send(NetworkMenu.PAGE, vertical > 0 ? -1 : 1, "");
            }
            return true;
        }
        if (inList(x, y)) {
            scroll = Math.clamp(scroll - (int) Math.signum(vertical), 0, Math.max(0, rows().size() - visibleRows()));
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        EditBox editor = exclusiveEditor();
        if (editor != null) {
            Button confirm = editor == serverName ? saveName : addPlayer;
            if (!editor.mouseClicked(x, y, button) && !confirm.mouseClicked(x, y, button)) {
                stopEditing(editor);
            }
            return true;
        }
        if (routerMapVisible() && routerMap.contains(x, y) && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            setFocused(null);
            routerMap.beginDrag();
            return true;
        }
        if (routerBufferVisible() && (button == GLFW.GLFW_MOUSE_BUTTON_LEFT || button == GLFW.GLFW_MOUSE_BUTTON_RIGHT)) {
            int cell = stockIndex(x, y);
            if (cell >= 0) {
                if (cell < rows().size()) {
                    send(button == GLFW.GLFW_MOUSE_BUTTON_RIGHT ? NetworkMenu.OTHER_ROW
                            : hasShiftDown() ? NetworkMenu.SHIFT_ROW : NetworkMenu.ROW, cell, "");
                }
                return true;
            }
        }
        if (inList(x, y)) {
            int index = listRow(y);
            if (accessPage()) {
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && index < rows().size()) {
                    selectedPlayer = rows().getCompound(index).getString("PlayerId");
                }
                return true;
            }
            if (index < rows().size()) {
                send(button == 1 ? NetworkMenu.OTHER_ROW : hasShiftDown() ? NetworkMenu.SHIFT_ROW : NetworkMenu.ROW, index, "");
            }
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return routerMapVisible() && routerMap.drag(dx, dy) || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (routerMapVisible() && routerMap.dragging() && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int index = routerMap.release(x, y);
            if (index >= 0) {
                send(NetworkMenu.ROW, index, "");
            }
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        EditBox editor = focusedEditor();
        if (editor == null) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            if (editor == serverName) {
                applyDeviceName();
            } else if (editor == playerId) {
                applyPlayerId();
            } else {
                SupplyLimit limit = supplyLimits.stream().filter(candidate -> candidate.field == editor).findFirst().orElse(null);
                if (limit == null) {
                    applyText();
                } else {
                    saveSupplyLimit(limit.kind, editor);
                }
            }
        } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            stopEditing(editor);
        } else {
            editor.keyPressed(keyCode, scanCode, modifiers);
        }
        return true;
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        EditBox editor = focusedEditor();
        if (editor == null) {
            return super.charTyped(character, modifiers);
        }
        editor.charTyped(character, modifiers);
        return true;
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        return focusedEditor() != null || super.keyReleased(keyCode, scanCode, modifiers);
    }

    private EditBox focusedEditor() {
        return getFocused() instanceof EditBox editor && editor.isFocused() && editor.visible ? editor : null;
    }

    private EditBox exclusiveEditor() {
        EditBox editor = focusedEditor();
        return editor == serverName || editor == playerId ? editor : null;
    }

    private void stopEditing(EditBox editor) {
        if (editor == serverName) {
            editor.setValue(menu.clientView.getString("Name"));
        }
        setFocused(null);
    }
}
