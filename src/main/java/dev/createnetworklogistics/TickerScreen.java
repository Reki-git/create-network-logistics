package dev.createnetworklogistics;

import static dev.createnetworklogistics.NetworkScreen.key;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

final class TickerScreen extends AbstractContainerScreen<NetworkMenu> {
    static final int WIDTH = 292, HEIGHT = 254;
    static final int MAP_X = 12, MAP_Y = 52, MAP_WIDTH = 268, MAP_HEIGHT = 101;
    private static final int BRASS = 0xFFAD8151, TEXT = 0xFFF2E0C8, MUTED = 0xFFC2B19B;
    private static final int GREEN = 0xFFB6D5A9, RED = 0xFFFF8880;
    private final RouterMap routerMap = new RouterMap();
    private EditBox address;
    private Button save;
    private Button regex;
    private Button receiving;
    private Button network;
    private Button automatic;
    private Button previous;
    private Button next;
    private String savedAddress;
    private boolean lastMap;
    private int lastPage = -1;

    TickerScreen(NetworkMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = WIDTH;
        imageHeight = HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        savedAddress = null;
        routerMap.reset();
        lastPage = -1;
        address = new EditBox(font, leftPos + 18, topPos + 68, 183, 13, key("ticker_address"));
        address.setHint(key("ticker_address"));
        address.setMaxLength(128);
        address.setBordered(false);
        address.setTextColor(TEXT & 0xFFFFFF);
        address.setTextColorUneditable(MUTED & 0xFFFFFF);
        addRenderableWidget(address);
        save = button(218, 63, 62, "set", () -> saveAddress(regexEnabled()));
        receiving = button(150, 84, 130, "ticker_receive_on", () -> send(NetworkMenu.TOGGLE, 1, ""));
        regex = button(12, 84, 130, "ticker_exact", () -> saveAddress(!regexEnabled()));
        regex.setTooltip(Tooltip.create(key("ticker_regex_hint")));
        network = button(181, 8, 99, "networks", () -> changeView(!menu.tickerMap()));
        automatic = button(181, 31, 99, "ticker_auto_network", () -> send(NetworkMenu.TOGGLE, 2, ""));
        previous = button(232, 156, 22, "previous", () -> send(NetworkMenu.PAGE, -1, ""));
        next = button(258, 156, 22, "next", () -> send(NetworkMenu.PAGE, 1, ""));
        updateWidgets();
    }

    private Button button(int x, int y, int width, String name, Runnable callback) {
        return addRenderableWidget(new BrassButton(leftPos + x, topPos + y, width, key(name), callback));
    }

    private void changeView(boolean open) {
        setFocused(null);
        send(NetworkMenu.TAB, open ? 1 : 0, "");
    }

    private boolean regexEnabled() {
        return menu.clientView.getBoolean("RegexIntercept");
    }

    private void saveAddress(boolean intercept) {
        if (save.active) {
            send(NetworkMenu.EDIT, intercept ? 1 : 0, address.getValue());
            setFocused(null);
        }
    }

    private void send(int action, int option, String value) {
        PacketDistributor.sendToServer(new NetworkPackets.Command(menu.containerId, action, option,
                menu.clientView.getInt("Revision"), value));
    }

    @Override
    public void render(GuiGraphics graphics, int x, int y, float partialTick) {
        updateWidgets();
        super.render(graphics, x, y, partialTick);
        renderTooltip(graphics, x, y);
        if (menu.tickerMap()) {
            routerMap.tooltip(graphics, font, x, y);
        }
    }

    private void updateWidgets() {
        boolean map = menu.tickerMap();
        int page = menu.clientView.getInt("Page");
        if (lastMap != map || lastPage != page) {
            routerMap.reset();
            lastMap = map;
            lastPage = page;
        }
        String current = menu.clientView.getString("Address");
        if (!current.equals(savedAddress)) {
            address.setValue(current);
            savedAddress = current;
        }
        boolean editable = menu.clientView.getBoolean("Editable");
        address.visible = save.visible = regex.visible = receiving.visible = !map;
        automatic.visible = previous.visible = next.visible = map;
        address.setEditable(editable);
        save.active = regex.active = receiving.active = editable;
        automatic.active = editable && menu.clientView.getBoolean("RouterBound");
        previous.active = page > 0;
        next.active = menu.clientView.getBoolean("More");
        network.setMessage(key(map ? "ticker_back_to_packages" : "networks"));
        regex.setMessage(key(regexEnabled() ? "ticker_regex" : "ticker_exact"));
        receiving.setMessage(key(menu.clientView.getBoolean("Accepting") ? "ticker_receive_on" : "ticker_receive_off"));
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int x, int y) {
        panel(graphics, 0, 0, WIDTH, HEIGHT, 0xFF8A6A47);
        panel(graphics, 2, 2, WIDTH - 2, HEIGHT - 2, 0xFF2C251F);
        panel(graphics, 5, 5, WIDTH - 5, 29, 0xFF513C2B);
        panel(graphics, 7, 5, WIDTH - 7, 6, BRASS);
        panel(graphics, 9, 30, WIDTH - 9, 49, 0xFF231E18);
        panel(graphics, 61, 164, 231, 252, 0xFF211B16);
        if (menu.tickerMap()) {
            panel(graphics, MAP_X - 1, MAP_Y - 1, MAP_X + MAP_WIDTH + 1, MAP_Y + MAP_HEIGHT + 1, 0xFF98734C);
            routerMap.render(graphics, font, menu.clientView, menu.clientView.getList("Rows", Tag.TAG_COMPOUND),
                    leftPos + MAP_X, topPos + MAP_Y, MAP_WIDTH, MAP_HEIGHT, "no_routers");
        } else {
            panel(graphics, 12, 63, 210, 81, 0xFF76583D);
            panel(graphics, 13, 64, 209, 80, 0xFF1F1A15);
            panel(graphics, 61, 114, 231, 154, 0xFF211B16);
        }
        menu.slots.stream().filter(slot -> slot.isActive()).forEach(slot ->
                StockGrid.drawSlot(graphics, leftPos + slot.x - 1, topPos + slot.y - 1, false));
    }

    private void panel(GuiGraphics graphics, int left, int top, int right, int bottom, int color) {
        graphics.fill(leftPos + left, topPos + top, leftPos + right, topPos + bottom, color);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int x, int y) {
        graphics.drawString(font, font.plainSubstrByWidth(title.getString(), 163), 12, 13, TEXT, false);
        boolean bound = menu.clientView.getBoolean("RouterBound");
        boolean online = menu.clientView.getBoolean("NetworkConnected");
        String router = menu.clientView.getString("Router");
        Component status = online ? bound ? key("ticker_linked_router").copy().append(router) : key("ticker_auto_online")
                : key(bound ? "ticker_bound_router_unavailable" : "network_disconnected");
        if (bound && !online && !router.isEmpty()) {
            status = status.copy().append(" · ").append(router);
        }
        graphics.fill(14, 37, 18, 41, online ? GREEN : RED);
        graphics.drawString(font, font.plainSubstrByWidth(status.getString(), menu.tickerMap() ? 151 : 252),
                24, 35, online ? TEXT : RED, false);
        graphics.drawString(font, playerInventoryTitle, NetworkMenu.TICKER_INVENTORY_X, 167, MUTED, false);
        if (menu.tickerMap()) {
            graphics.drawString(font, font.plainSubstrByWidth(key("ticker_map_help").getString(), 214), 12, 157, MUTED, false);
            return;
        }
        graphics.drawString(font, key("ticker_address"), 12, 53, MUTED, false);
        graphics.drawString(font, key("ticker_buffer"), NetworkMenu.TICKER_INVENTORY_X, 104, TEXT, false);
        long used = menu.slots.stream().skip(36).filter(slot -> slot.hasItem()).count();
        String fill = used + "/" + NetworkMenu.TICKER_PACKAGE_SLOTS;
        graphics.drawString(font, fill, 226 - font.width(fill), 104, used == NetworkMenu.TICKER_PACKAGE_SLOTS ? RED : MUTED, false);
        String notice = menu.clientView.getString("Notice");
        if (!notice.isBlank()) {
            graphics.drawCenteredString(font, Component.translatable(notice), imageWidth / 2, 155, RED);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (menu.tickerMap() && routerMap.contains(x, y) && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            setFocused(null);
            routerMap.beginDrag();
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return menu.tickerMap() && routerMap.drag(dx, dy) || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (menu.tickerMap() && routerMap.dragging() && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int index = routerMap.release(x, y);
            if (index >= 0) {
                send(NetworkMenu.ROW, index, "");
            }
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (menu.tickerMap() && routerMap.contains(x, y)) {
            routerMap.zoom(x, y, vertical);
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!address.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE && menu.tickerMap()) {
                changeView(false);
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            saveAddress(regexEnabled());
        } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            address.setValue(savedAddress == null ? "" : savedAddress);
            setFocused(null);
        } else {
            address.keyPressed(keyCode, scanCode, modifiers);
        }
        return true;
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (address.isFocused()) {
            address.charTyped(character, modifiers);
            return true;
        }
        return super.charTyped(character, modifiers);
    }

    private final class BrassButton extends Button {
        BrassButton(int x, int y, int width, Component label, Runnable callback) {
            super(x, y, width, 16, label, ignored -> callback.run(), DEFAULT_NARRATION);
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            boolean highlight = active && isHoveredOrFocused();
            graphics.fill(x, y, x + width, y + height, highlight ? 0xFFE1B276 : 0xFF8C6B49);
            graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1,
                    highlight ? 0xFF715133 : active ? 0xFF503C2A : 0xFF342D25);
            renderScrollingString(graphics, font, 4, active ? TEXT : MUTED);
        }
    }
}
