package dev.createnetworklogistics;

import static dev.createnetworklogistics.NetworkScreen.key;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

final class TerminalScreen extends AbstractContainerScreen<NetworkMenu> {
    private static final int STOCK_X = 8, STOCK_Y = 42, STOCK_RIGHT = 177;
    private static final int LIST_ROW_H = 18;
    private static final int TEXT = 0xFFF4E1C6, BRASS = 0xFFECC17F;
    private static final int CAPACITY_X = 235, CAPACITY_WIDTH = 53, ITEM_CAPACITY_Y = 156, FLUID_CAPACITY_Y = 194;
    private static Supplier<String> jeiText = () -> null;
    private static Consumer<String> setJeiText = value -> {};

    private final StockGrid stock = new StockGrid();
    private final RouterMap routerMap = new RouterMap();
    private final List<Button> tabs = new ArrayList<>();
    private EditBox search;
    private Button searchButton;
    private Button sortButton;
    private Button directionButton;
    private Button organize;
    private final List<Button> sortOptions = new ArrayList<>();
    private boolean sortOpen;
    private String stockQuery = "";
    private String sentStockQuery = "";
    private String lastJeiText;
    private boolean updatingSearch;
    private Button previous;
    private Button next;
    private int lastTab = -1;
    private int lastPage = -1;
    private int scroll;
    private int ingredientDrag;
    private ItemStack ingredientPreview = ItemStack.EMPTY;
    private boolean shiftStockDrag;
    private int hoverSlot = -1;
    private final Set<CompoundTag> sweptItems = new HashSet<>();
    private ShiftClick pendingClick;
    private InventoryShift pendingInventory;
    private long pendingCraft;
    private boolean rightStockHeld;
    private NetworkPackets.Command pendingRightClick;
    private CompoundTag wheelSample;
    private double wheelRemainder;
    private int lastReceiving;
    private int lastSending;
    private long lastReceivedAt = -1;
    private long lastSentAt = -1;
    private long receivedUntil;
    private long sentUntil;
    record ShiftClick(int slot, int revision, long deadline) {
        NetworkPackets.Command batch(int menu) {
            return new NetworkPackets.Command(menu, NetworkMenu.WITHDRAW_BATCH, slot, revision, "");
        }
    }

    private record InventoryShift(int slot, ItemStack sample, long deadline) {}

    TerminalScreen(NetworkMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 296;
        imageHeight = 238;
    }

    static void jeiSearch(Supplier<String> read, Consumer<String> write) {
        jeiText = read;
        setJeiText = write;
    }

    @Override
    protected void init() {
        super.init();
        tabs.clear();
        sortOptions.clear();
        sortOpen = false;
        clearStockDrag();
        clearRightClick();
        String[] labels = {"stock_tab", "terminal_network", "terminal_server"};
        for (int i = 0; i < labels.length; i++) {
            final int tab = i;
            tabs.add(button(106 + i * 61, 6, 59, labels[i], () -> send(NetworkMenu.TAB, tab, "")));
        }
        search = new EditBox(font, leftPos + 8, topPos + 25, 90, 14, key("search"));
        search.setMaxLength(128);
        search.setHint(key("search"));
        if (stockVisible()) {
            search.setValue(stockQuery);
        }
        search.setResponder(this::editedSearch);
        addRenderableWidget(search);
        searchButton = button(102, 24, 71, "search", this::submitSearch);
        sortButton = button(101, 24, 53, "sort_name", () -> sortOpen = !sortOpen);
        sortButton.setTooltip(Tooltip.create(key("sort_stock")));
        directionButton = button(156, 24, 21, "sort_ascending", () -> changeSort(currentSort(), !descending()));
        for (TerminalStock.Sort order : TerminalStock.Sort.values()) {
            Button option = Button.builder(sortLabel(order), ignored -> changeSort(order, descending()))
                    .bounds(leftPos + 101, topPos + STOCK_Y + order.ordinal() * 16, 76, 16).build();
            addWidget(option);
            sortOptions.add(option);
        }
        previous = button(122, 134, 24, "previous", () -> send(NetworkMenu.PAGE, -1, ""));
        next = button(149, 134, 24, "next", () -> send(NetworkMenu.PAGE, 1, ""));
        organize = button(50, 134, 69, "organize_storage", () -> send(NetworkMenu.ORGANIZE_STORAGE, 0, ""));
        organize.setTooltip(Tooltip.create(key("organize_storage_help")));
        updateSortWidgets();
    }

    private Button button(int x, int y, int width, String label, Runnable action) {
        return addRenderableWidget(Button.builder(key(label), ignored -> action.run())
                .bounds(leftPos + x, topPos + y, width, 16).build());
    }

    private void submitSearch() {
        if (stockVisible()) {
            flushStockSearch();
        } else {
            send(NetworkMenu.FILTER, 0, search.getValue());
        }
        setFocused(null);
        scroll = 0;
    }

    private void editedSearch(String value) {
        if (!updatingSearch && stockVisible()) {
            stockQuery = value;
            if (jeiText.get() != null) {
                setJeiText.accept(value);
                lastJeiText = jeiText.get();
            }
        }
    }

    private void setDisplayedSearch(String value) {
        updatingSearch = true;
        search.setValue(value);
        updatingSearch = false;
    }

    private void flushStockSearch() {
        if (!stockQuery.equals(sentStockQuery)) {
            send(NetworkMenu.FILTER, 0, stockQuery);
            sentStockQuery = stockQuery;
        }
    }

    private TerminalStock.Sort currentSort() {
        var values = TerminalStock.Sort.values();
        return values[Math.clamp(menu.clientView.getInt("StockSort"), 0, values.length - 1)];
    }

    private boolean descending() { return menu.clientView.getBoolean("StockDescending"); }

    private static Component sortLabel(TerminalStock.Sort sort) {
        return key("sort_" + sort.name().toLowerCase(Locale.ROOT));
    }

    private void changeSort(TerminalStock.Sort sort, boolean descending) {
        sortOpen = false;
        setFocused(null);
        send(NetworkMenu.SORT_STOCK, sort.ordinal(), descending ? "descending" : "ascending");
    }

    private void updateSortWidgets() {
        boolean show = stockVisible();
        organize.visible = show;
        organize.active = menu.clientView.getBoolean("CanOrganize");
        sortButton.visible = show;
        directionButton.visible = show;
        searchButton.visible = !show;
        sortButton.setMessage(sortLabel(currentSort()).copy().append(" ▾"));
        directionButton.setMessage(Component.literal(descending() ? "↓" : "↑"));
        directionButton.setTooltip(Tooltip.create(key(descending() ? "sort_descending" : "sort_ascending")));
        for (Button option : sortOptions) {
            option.visible = show && sortOpen;
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xFF98704A);
        fill(graphics, 2, 2, imageWidth - 2, imageHeight - 2, 0xFF36291F);
        fill(graphics, 4, 4, imageWidth - 4, 23, 0xFF6F4C33);
        fill(graphics, 65, 153, 231, 232, 0xFF291F18);
        fill(graphics, 183, 41, 289, 131, 0xFF291F18);
        for (var slot : menu.slots) {
            StockGrid.drawSlot(graphics, leftPos + slot.x - 1, topPos + slot.y - 1, false);
        }
        for (int i = 0; i < 9; i++) {
            if ((ingredientDrag & 1 << i) != 0) {
                int x = NetworkMenu.CRAFT_SLOTS_X + i % 3 * NetworkMenu.SLOT_SIZE;
                int y = NetworkMenu.CRAFT_SLOTS_Y + i / 3 * NetworkMenu.SLOT_SIZE;
                fill(graphics, x, y, x + 16, y + 16, 0xFF8A6240);
            }
        }
        if (stockVisible()) {
            stock.render(graphics, font, rows(), leftPos + STOCK_X, topPos + STOCK_Y, stockIndex(mouseX, mouseY));
        } else if (routerMapVisible()) {
            routerMap.render(graphics, font, menu.clientView, rows(), leftPos + STOCK_X, topPos + STOCK_Y,
                    STOCK_RIGHT - STOCK_X, StockGrid.HEIGHT, "no_routers");
        } else {
            renderChoices(graphics, mouseX, mouseY);
        }
        if (menu.mode == NetworkMenu.Mode.CRAFTING) {
            int x = NetworkMenu.CRAFT_RESULT_X - 14;
            int y = NetworkMenu.CRAFT_RESULT_Y + 7;
            fill(graphics, x, y, x + 8, y + 2, BRASS);
            fill(graphics, x + 6, y - 2, x + 8, y + 4, BRASS);
            fill(graphics, x + 8, y - 1, x + 9, y + 3, BRASS);
        }
        progressBar(graphics, 118, lastReceiving, receivedUntil, "ReceiveProgress", 0xFFACCF94);
        progressBar(graphics, 128, lastSending, sentUntil, "SendProgress", BRASS);
    }

    private void progressBar(GuiGraphics graphics, int y, int pending, long completedUntil, String progress, int color) {
        if (pending > 0 || completedUntil > Util.getMillis()) {
            int percent = pending > 0 ? Math.clamp(menu.clientView.getInt(progress), 0, 100) : 100;
            fill(graphics, 240, y, 282, y + 3, 0xFF503A2B);
            fill(graphics, 240, y, 240 + percent * 42 / 100, y + 3, color);
        }
    }

    @Override
    protected void renderSlot(GuiGraphics graphics, Slot slot) {
        int ingredient = slot.index - 36;
        if (menu.mode == NetworkMenu.Mode.CRAFTING && ingredient >= 0 && ingredient < 9
                && (ingredientDrag & 1 << ingredient) != 0 && !ingredientPreview.isEmpty()) {
            ItemStack present = slot.getItem();
            if (present.isEmpty() || ItemStack.isSameItemSameComponents(present, ingredientPreview)
                    && present.getCount() < present.getMaxStackSize()) {
                renderSlotContents(graphics, ingredientPreview.copyWithCount(present.getCount() + 1), slot, null);
                return;
            }
        }
        super.renderSlot(graphics, slot);
    }

    private void fill(GuiGraphics graphics, int x, int y, int right, int bottom, int color) {
        graphics.fill(leftPos + x, topPos + y, leftPos + right, topPos + bottom, color);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        text(graphics, title.getString(), 8, 10, 89, BRASS);
        text(graphics, playerInventoryTitle.getString(), 9, 153, 54, TEXT);
        text(graphics, key("page").getString() + " " + (lastPage + 1), 9, 139, 40, BRASS);
        if (menu.mode == NetworkMenu.Mode.CRAFTING) {
            graphics.drawString(font, key("crafting_grid"), 192, 46, BRASS, false);
        } else {
            graphics.drawString(font, key("stock_status"), 190, 49, BRASS, false);
            if (!serverUnavailable()) {
                Component state = menu.clientView.getBoolean("Online") ? key("online") : key("unbound");
                graphics.drawString(font, state, 190, 65, TEXT, false);
            }
        }
        if (serverUnavailable()) {
            int y = serverStatusY();
            text(graphics, key("server_unavailable").getString(), 190, y, 100, 0xFFFF9696);
            text(graphics, key("server_no_transfer").getString(), 190, y + 10, 100, 0xFFFF9696);
        }
        selectedName(graphics, "terminal_network", "Router", 23);
        selectedName(graphics, "terminal_server", "Target", 32);
        if (stockVisible()) {
            if (menu.clientView.getBoolean("ItemCapacityShown")) {
                drawCapacity(graphics, ITEM_CAPACITY_Y, "capacity_items", "ItemsUsed", "ItemCapacity");
                drawSlotCount(graphics, ITEM_CAPACITY_Y, "Item");
            }
            if (menu.clientView.getBoolean("FluidCapacityShown")) {
                drawCapacity(graphics, FLUID_CAPACITY_Y, "capacity_fluids", "FluidUsed", "FluidCapacity");
                drawSlotCount(graphics, FLUID_CAPACITY_Y, "Fluid");
            }
        }
        boolean receiveBar = lastReceiving > 0 || receivedUntil > Util.getMillis();
        boolean sendBar = lastSending > 0 || sentUntil > Util.getMillis();
        if (receiveBar) {
            text(graphics, key("receiving").getString(), 188, 114, 49, TEXT);
        }
        if (sendBar) {
            text(graphics, key("sending").getString(), 188, 124, 49, TEXT);
        }
        String organized = menu.clientView.getString("OrganizeNotice");
        String notice = stockVisible() && !organized.isBlank() ? "logistics.gui." + organized : menu.clientView.getString("Notice");
        if (!receiveBar && !sendBar && !notice.isBlank() && (menu.clientView.getBoolean("DraftPending") || !notice.equals("logistics.jei.waiting"))) {
            text(graphics, Component.translatable(notice).getString(), 190, 115, 92, BRASS);
        }
        if (rows().isEmpty() && lastTab > 1) {
            String empty = lastTab == 2 ? "no_servers" : "empty_stock";
            graphics.drawCenteredString(font, key(empty), STOCK_X + StockGrid.WIDTH / 2, 81, TEXT);
        }
    }

    static int capacityPercent(long used, long capacity) {
        return capacity <= 0 ? -1 : (int) Math.clamp(used * 100d / capacity, 0, 100);
    }

    static int capacityColor(int percent) {
        return percent < 70 ? 0xFF65B65D : percent < 90 ? 0xFFE6A34E : 0xFFE45C52;
    }

    private void drawCapacity(GuiGraphics graphics, int y, String label, String usedKey, String capacityKey) {
        long used = menu.clientView.getLong(usedKey);
        long capacity = menu.clientView.getLong(capacityKey);
        int percent = capacityPercent(used, capacity);
        graphics.drawString(font, key(label).copy().append(percent < 0 ? " —" : " " + percent + "%"),
                CAPACITY_X, y, TEXT, false);
        graphics.fill(CAPACITY_X, y + 11, CAPACITY_X + CAPACITY_WIDTH, y + 17, 0xFF261D16);
        if (percent >= 0) {
            int filled = (int) Math.round((CAPACITY_WIDTH - 2) * Math.clamp((double) used / capacity, 0, 1));
            graphics.fill(CAPACITY_X + 1, y + 12, CAPACITY_X + 1 + filled, y + 16, capacityColor(percent));
        }
    }

    private void capacityTooltip(GuiGraphics graphics, int mouseX, int mouseY, boolean fluid) {
        int y = fluid ? FLUID_CAPACITY_Y : ITEM_CAPACITY_Y;
        if (!stockVisible() || !menu.clientView.getBoolean(fluid ? "FluidCapacityShown" : "ItemCapacityShown")
                || !isHovering(CAPACITY_X, y, CAPACITY_WIDTH, 29, mouseX, mouseY)) {
            return;
        }
        long used = menu.clientView.getLong(fluid ? "FluidUsed" : "ItemsUsed");
        long capacity = menu.clientView.getLong(fluid ? "FluidCapacity" : "ItemCapacity");
        var format = NumberFormat.getIntegerInstance();
        Component text = capacity == 0 ? key("capacity_empty")
                : fluid ? Component.translatable("logistics.gui.fluid_capacity_tooltip", StockGrid.formatFluidAmount(used),
                        StockGrid.formatFluidAmount(capacity))
                : Component.translatable("logistics.gui.capacity_tooltip", format.format(used), format.format(capacity), key("item_unit"));
        String kind = fluid ? "Fluid" : "Item";
        Component slots = Component.translatable("logistics.gui.capacity_slots",
                format.format(menu.clientView.getLong("Empty" + kind + "Slots")),
                format.format(menu.clientView.getLong(kind + "Slots")));
        graphics.renderTooltip(font, List.of(text, slots,
                key(fluid ? "capacity_existing_fluids" : "capacity_existing_stacks")), Optional.empty(), mouseX, mouseY);
    }

    private void drawSlotCount(GuiGraphics graphics, int y, String kind) {
        long empty = menu.clientView.getLong("Empty" + kind + "Slots");
        long total = menu.clientView.getLong(kind + "Slots");
        String label = Component.translatable("logistics.gui.capacity_slots_short", StockGrid.formatCount(empty),
                StockGrid.formatCount(total)).getString();
        text(graphics, label, CAPACITY_X, y + 20, CAPACITY_WIDTH + 1, empty == 0 && total > 0 ? capacityColor(100) : TEXT);
    }

    private void selectedName(GuiGraphics graphics, String label, String field, int y) {
        String value = menu.clientView.getString(field);
        text(graphics, key(label).getString() + "  " + (value.isBlank() ? key("unbound").getString() : value),
                190, y, 92, TEXT);
    }

    private void text(GuiGraphics graphics, String label, int x, int y, int width, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(label, width), x, y, color, false);
    }

    private void renderChoices(GuiGraphics graphics, int mouseX, int mouseY) {
        fill(graphics, STOCK_X, STOCK_Y, STOCK_RIGHT, STOCK_Y + StockGrid.HEIGHT, 0xFF211A15);
        ListTag rows = rows();
        scroll = Math.clamp(scroll, 0, Math.max(0, rows.size() - NetworkMenu.STOCK_ROWS));
        int hovered = choiceIndex(mouseX, mouseY);
        for (int i = scroll; i < Math.min(rows.size(), scroll + NetworkMenu.STOCK_ROWS); i++) {
            int y = STOCK_Y + (i - scroll) * LIST_ROW_H;
            if (i == hovered || i % 2 == 0) {
                fill(graphics, STOCK_X, y, STOCK_RIGHT, y + LIST_ROW_H, i == hovered ? 0xFF664831 : 0xFF32271E);
            }
            var row = rows.getCompound(i);
            String amount = row.contains("Fluid") ? StockGrid.formatFluidAmount(row.getLong("Count")) : "";
            int right = STOCK_RIGHT - 4;
            int amountX = right - font.width(amount);
            graphics.drawString(font, font.plainSubstrByWidth(row.getString("Label"), amountX - STOCK_X - 9),
                    leftPos + STOCK_X + 5, topPos + y + 5, TEXT, false);
            graphics.drawString(font, amount, leftPos + amountX, topPos + y + 5, BRASS, false);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int receiving = menu.clientView.getInt("Receiving");
        int sending = menu.clientView.getInt("Sending");
        long now = Util.getMillis();
        long receivedAt = menu.clientView.getLong("ReceiveDelivered");
        long sentAt = menu.clientView.getLong("SendDelivered");
        if (lastReceivedAt >= 0 && receivedAt > lastReceivedAt) {
            receivedUntil = now + 500;
        }
        if (lastSentAt >= 0 && sentAt > lastSentAt) {
            sentUntil = now + 500;
        }
        lastReceivedAt = receivedAt;
        lastSentAt = sentAt;
        lastReceiving = receiving;
        lastSending = sending;
        int tab = menu.clientView.getInt("Tab");
        int page = menu.clientView.getInt("Page");
        if (lastTab != tab) {
            lastTab = tab;
            setDisplayedSearch(tab == 0 ? stockQuery : "");
            lastJeiText = null;
            sortOpen = false;
            scroll = 0;
            routerMap.reset();
        }
        if (lastPage != page) {
            scroll = 0;
            lastPage = page;
            routerMap.reset();
        }
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).active = i != tab;
        }
        previous.active = page > 0;
        next.active = menu.clientView.getBoolean("More");
        if (serverUnavailable()) {
            pendingClick = null;
            pendingRightClick = null;
            rightStockHeld = false;
            clearStockDrag();
        }
        updateSortWidgets();
        super.render(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
        if (stockVisible()) {
            if (sortOpen) {
                graphics.pose().pushPose();
                graphics.pose().translate(0, 0, 350);
                sortOptions.forEach(option -> option.render(graphics, mouseX, mouseY, partialTick));
                graphics.pose().popPose();
                if (sortOptions.stream().anyMatch(option -> option.isMouseOver(mouseX, mouseY))) {
                    return;
                }
            }
            stock.tooltip(graphics, font, stockIndex(mouseX, mouseY), mouseX, mouseY);
            capacityTooltip(graphics, mouseX, mouseY, false);
            capacityTooltip(graphics, mouseX, mouseY, true);
        } else if (routerMapVisible()) {
            routerMap.tooltip(graphics, font, mouseX, mouseY);
        } else {
            int index = choiceIndex(mouseX, mouseY);
            if (index >= 0 && index < rows().size()) {
                graphics.renderTooltip(font, Component.literal(rows().getCompound(index).getString("Label")), mouseX, mouseY);
            }
        }
        if (menu.clientView.getBoolean("ReadOnly") && isHovering(190, serverStatusY(), 100, 20, mouseX, mouseY)) {
            graphics.renderTooltip(font, key("server_saved_stock"), mouseX, mouseY);
        }
    }

    private boolean serverUnavailable() { return menu.clientView.getBoolean("ServerUnavailable"); }

    private int serverStatusY() { return menu.mode == NetworkMenu.Mode.CRAFTING ? 133 : 65; }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (stockVisible() && sortOpen) {
            if (sortButton.mouseClicked(x, y, button) || directionButton.mouseClicked(x, y, button)) {
                return true;
            }
            for (Button option : sortOptions) {
                if (option.isMouseOver(x, y)) {
                    option.mouseClicked(x, y, button);
                    return true;
                }
            }
            sortOpen = false;
        }
        if (menu.mode == NetworkMenu.Mode.CRAFTING && button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && menu.clientView.getBoolean("RemoteCursor") && !menu.getCarried().isEmpty()) {
            int slot = craftIngredient(x, y);
            if (slot >= 0) {
                ingredientDrag = 1 << slot;
                ingredientPreview = menu.getCarried().copyWithCount(1);
                return true;
            }
        }
        if (routerMapVisible() && routerMap.contains(x, y) && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            setFocused(null);
            routerMap.beginDrag();
            return true;
        }
        if (menu.mode == NetworkMenu.Mode.CRAFTING && button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && isHovering(NetworkMenu.CRAFT_RESULT_X, NetworkMenu.CRAFT_RESULT_Y, 16, 16, x, y)) {
            setFocused(null);
            long now = Util.getMillis();
            if (hasShiftDown() && pendingCraft >= now) {
                pendingCraft = 0;
                send(NetworkMenu.CRAFT, 2, "");
            } else if (hasShiftDown()) {
                flushCraftClick();
                pendingCraft = now + 250;
            } else {
                flushCraftClick();
                send(NetworkMenu.CRAFT, 0, "");
            }
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && hasShiftDown() && menu.getCarried().isEmpty()) {
            for (int i = 0; i < 36; i++) {
                Slot slot = menu.getSlot(i);
                if (slot.hasItem() && isHovering(slot.x, slot.y, 16, 16, x, y)) {
                    shiftInventory(i, slot.getItem());
                    return true;
                }
            }
        }
        boolean stockView = stockVisible();
        int index = stockView ? stockIndex(x, y) : routerMapVisible() ? -1 : choiceIndex(x, y);
        if (index >= 0 && (button == GLFW.GLFW_MOUSE_BUTTON_LEFT || button == GLFW.GLFW_MOUSE_BUTTON_RIGHT)) {
            setFocused(null);
            if (stockView && serverUnavailable()) {
                return true;
            }
            if (stockView && menu.getCarried().is(net.minecraft.world.item.Items.BUCKET)
                    && index < rows().size() && rows().getCompound(index).contains("Fluid")) {
                send(NetworkMenu.ROW, index, "");
                return true;
            }
            if (stockView && button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                rightStockHeld = true;
                int revision = menu.clientView.getInt("Revision");
                pendingRightClick = index < rows().size()
                        ? new NetworkPackets.Command(menu.containerId, NetworkMenu.OTHER_ROW, index, revision, "")
                        : !menu.getCarried().isEmpty()
                                ? new NetworkPackets.Command(menu.containerId, NetworkMenu.DEPOSIT, NetworkMenu.OTHER_ROW, revision, "")
                                : null;
                return true;
            }
            if (stockView && hasShiftDown()) {
                if (menu.getCarried().isEmpty()) {
                    clearStockDrag();
                    shiftStockDrag = true;
                    hoverSlot = index;
                    if (index < rows().size()) {
                        sweptItems.add(rows().getCompound(index).getCompound("Stack"));
                    }
                }
                if (handleShiftClick(index)) {
                    return true;
                }
            }
            if (index < rows().size()) {
                int action = button == GLFW.GLFW_MOUSE_BUTTON_RIGHT ? NetworkMenu.OTHER_ROW
                        : hasShiftDown() ? NetworkMenu.SHIFT_ROW : NetworkMenu.ROW;
                send(action, index, "");
            } else if (stockVisible() && !menu.getCarried().isEmpty()) {
                send(NetworkMenu.DEPOSIT, button == GLFW.GLFW_MOUSE_BUTTON_LEFT ? NetworkMenu.ROW : NetworkMenu.OTHER_ROW, "");
            }
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    private boolean handleShiftClick(int index) {
        long now = Util.getMillis();
        ShiftClick first = pendingClick;
        if (first != null && first.slot == index && now <= first.deadline) {
            pendingClick = null;
            PacketDistributor.sendToServer(first.batch(menu.containerId));
            return true;
        }
        completeShiftClick();
        var currentRows = rows();
        if (index >= currentRows.size()) {
            return false;
        }
        CompoundTag row = currentRows.getCompound(index);
        if (!row.getCompound("Stack").isEmpty()) {
            int revision = menu.clientView.getInt("Revision");
            pendingClick = new ShiftClick(index, revision, now + 250);
        }
        return true;
    }

    private void shiftInventory(int slot, ItemStack item) {
        if (serverUnavailable()) {
            return;
        }
        long now = Util.getMillis();
        if (pendingInventory != null && pendingInventory.deadline() >= now
                && ItemStack.isSameItemSameComponents(item, pendingInventory.sample())) {
            pendingInventory = null;
            send(NetworkMenu.DEPOSIT_INVENTORY, slot, "all");
        } else {
            flushInventoryClick();
            pendingInventory = new InventoryShift(slot, item.copyWithCount(1), now + 250);
        }
    }

    private void flushInventoryClick() {
        var click = pendingInventory;
        pendingInventory = null;
        if (click != null && !serverUnavailable()
                && ItemStack.isSameItemSameComponents(menu.getSlot(click.slot()).getItem(), click.sample())) {
            send(NetworkMenu.DEPOSIT_INVENTORY, click.slot(), "");
        }
    }

    private void flushCraftClick() {
        if (pendingCraft != 0) {
            pendingCraft = 0;
            send(NetworkMenu.CRAFT, 1, "");
        }
    }

    private void completeShiftClick() {
        ShiftClick click = pendingClick;
        pendingClick = null;
        if (click == null || !stockVisible()) {
            return;
        }
        send(NetworkMenu.SHIFT_ROW, click.slot, click.revision, "");
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (stockVisible()) {
            String current = jeiText.get();
            if (current != null && !Objects.equals(current, lastJeiText)) {
                lastJeiText = current;
                setDisplayedSearch(current);
                stockQuery = search.getValue();
            }
            flushStockSearch();
        }
        if (pendingClick != null && Util.getMillis() >= pendingClick.deadline) {
            completeShiftClick();
        }
        if (pendingInventory != null && Util.getMillis() >= pendingInventory.deadline()) {
            flushInventoryClick();
        }
        if (pendingCraft != 0 && Util.getMillis() >= pendingCraft) {
            flushCraftClick();
        }
        if (!hasShiftDown() || !stockVisible()) {
            clearStockDrag();
        }
    }

    private void clearStockDrag() {
        shiftStockDrag = false;
        sweptItems.clear();
        hoverSlot = -1;
    }

    private void clearRightClick() {
        rightStockHeld = false;
        pendingRightClick = null;
        wheelSample = null;
        wheelRemainder = 0;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (ingredientDrag != 0 && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int steps = Math.clamp((int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)) / 4), 1, 256);
            for (int step = 1; step <= steps; step++) {
                double remaining = 1 - (double) step / steps;
                int slot = craftIngredient(x - dx * remaining, y - dy * remaining);
                if (slot >= 0) {
                    ingredientDrag |= 1 << slot;
                }
            }
            return true;
        }
        if (shiftStockDrag && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && hasShiftDown()
                && stockVisible() && !sortOpen && menu.getCarried().isEmpty()) {
            int steps = Math.clamp((int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)) / 4), 1, 256);
            var currentRows = rows();
            for (int step = 1; step <= steps; step++) {
                double remaining = 1 - (double) step / steps;
                int slot = stockIndex(x - dx * remaining, y - dy * remaining);
                if (slot == hoverSlot) {
                    continue;
                }
                hoverSlot = slot;
                completeShiftClick();
                if (slot >= 0 && slot < currentRows.size()) {
                    CompoundTag sample = currentRows.getCompound(slot).getCompound("Stack");
                    if (!sample.isEmpty() && sweptItems.add(sample)) {
                        send(NetworkMenu.SHIFT_ROW, slot, "");
                    }
                }
            }
            return true;
        }
        return routerMapVisible() && routerMap.drag(dx, dy) || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && shiftStockDrag) {
            clearStockDrag();
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && rightStockHeld) {
            NetworkPackets.Command click = pendingRightClick;
            clearRightClick();
            if (click != null && stockVisible() && !sortOpen) {
                PacketDistributor.sendToServer(click);
            }
            return true;
        }
        if (ingredientDrag != 0 && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            send(NetworkMenu.CRAFT_DRAG, ingredientDrag, "");
            ingredientDrag = 0;
            ingredientPreview = ItemStack.EMPTY;
            return true;
        }
        if (routerMapVisible() && routerMap.dragging() && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int index = routerMap.release(x, y);
            if (index >= 0) {
                send(NetworkMenu.ROW, index, "");
            }
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    private int craftIngredient(double x, double y) {
        double localX = x - leftPos - NetworkMenu.CRAFT_SLOTS_X;
        double localY = y - topPos - NetworkMenu.CRAFT_SLOTS_Y;
        int pitch = NetworkMenu.SLOT_SIZE;
        return localX >= 0 && localY >= 0 && localX < pitch * 3 && localY < pitch * 3
                ? (int) (localY / pitch) * 3 + (int) (localX / pitch) : -1;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (routerMapVisible() && routerMap.contains(x, y)) {
            routerMap.zoom(x, y, vertical);
            return true;
        }
        int slot = stockVisible() ? stockIndex(x, y) : -1;
        if (slot >= 0 && vertical != 0) {
            if (sortOpen) {
                return true;
            }
            if (rightStockHeld && hasShiftDown()) {
                pendingRightClick = null;
                var visibleRows = rows();
                CompoundTag sample = slot < visibleRows.size() ? visibleRows.getCompound(slot).getCompound("Stack") : new CompoundTag();
                if (!sample.equals(wheelSample)) {
                    wheelSample = sample;
                    wheelRemainder = 0;
                }
                if (!sample.isEmpty()) {
                    double movement = wheelRemainder + Math.abs(vertical);
                    int steps = Math.min(NetworkMenu.INSTANT_ITEM_LIMIT, (int) movement);
                    wheelRemainder = movement - Math.floor(movement);
                    if (steps > 0) {
                        send(NetworkMenu.WITHDRAW_WHEEL, slot, Integer.toString(steps));
                    }
                }
                return true;
            }
            if (vertical > 0 ? previous.active : next.active) {
                send(NetworkMenu.PAGE, vertical > 0 ? -1 : 1, "");
            }
            return true;
        }
        if (!stockVisible() && choiceIndex(x, y) >= 0) {
            scroll = Math.clamp(scroll - (int) Math.signum(vertical), 0, Math.max(0, rows().size() - NetworkMenu.STOCK_ROWS));
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (sortOpen && keyCode == GLFW.GLFW_KEY_ESCAPE) {
            sortOpen = false;
            setFocused(null);
            return true;
        }
        if (!search.isFocused()) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            submitSearch();
        } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            setFocused(null);
        } else {
            search.keyPressed(keyCode, scanCode, modifiers);
        }
        return true;
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (!hasShiftDown()) {
            clearStockDrag();
            wheelRemainder = 0;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (search.isFocused()) {
            search.charTyped(character, modifiers);
            return true;
        }
        return super.charTyped(character, modifiers);
    }

    private boolean stockVisible() {
        return menu.clientView.getInt("Tab") == 0;
    }

    private boolean routerMapVisible() {
        return menu.clientView.getInt("Tab") == 1;
    }

    private int stockIndex(double x, double y) {
        return StockGrid.cellAt(leftPos + STOCK_X, topPos + STOCK_Y, x, y);
    }

    private int choiceIndex(double x, double y) {
        double rowY = y - topPos - STOCK_Y;
        return x >= leftPos + STOCK_X && x < leftPos + STOCK_RIGHT && rowY >= 0 && rowY < StockGrid.HEIGHT
                ? scroll + (int) (rowY / LIST_ROW_H) : -1;
    }

    private ListTag rows() {
        return menu.clientView.getList("Rows", Tag.TAG_COMPOUND);
    }

    private void send(int action, int row, String value) {
        if (action == NetworkMenu.TAB || action == NetworkMenu.PAGE || action == NetworkMenu.FILTER
                || action == NetworkMenu.SORT_STOCK || action == NetworkMenu.ORGANIZE_STORAGE) {
            completeShiftClick();
            clearStockDrag();
            clearRightClick();
        }
        send(action, row, menu.clientView.getInt("Revision"), value);
    }

    private void send(int action, int row, int revision, String value) {
        PacketDistributor.sendToServer(new NetworkPackets.Command(menu.containerId, action, row, revision, value));
    }
}
