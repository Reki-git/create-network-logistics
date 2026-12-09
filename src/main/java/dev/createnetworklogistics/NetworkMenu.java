package dev.createnetworklogistics;

import dev.createnetworklogistics.StorageNetwork.Withdrawal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import com.simibubi.create.content.logistics.box.PackageItem;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidType;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.SlotItemHandler;
import net.neoforged.neoforge.network.PacketDistributor;

final class NetworkMenu extends AbstractContainerMenu {
    enum Mode {
        SERVER, ROUTER, BEACON, TERMINAL, CRAFTING, TICKER, PORT;

        boolean hasPlayerInventory() { return this == TERMINAL || this == CRAFTING; }
        boolean map() { return this == BEACON; }
        boolean hasAccessSettings() { return this == SERVER || this == ROUTER || this == BEACON; }
    }

    static final int TAB = 0, ROW = 1, SHIFT_ROW = 2, OTHER_ROW = 3, EDIT = 4, TOGGLE = 5, FILTER = 6,
            PAGE = 7, DEPOSIT = 8, CRAFT = 9, CLAIM = 10, FILL_RECIPE = 11, VIEWPORT = 12,
            ACCESS_PAGE = 13, ACCESS_MODE = 14, ACCESS_ADD = 15, ACCESS_REMOVE = 16, ACCESS_JOIN = 17,
            WITHDRAW_BATCH = 18, CRAFT_DRAG = 19, SET_SUPPLY_LIMIT = 20, SORT_STOCK = 21, WITHDRAW_WHEEL = 22,
            ORGANIZE_STORAGE = 23, TOGGLE_BEACON_BEAM = 24, DEPOSIT_INVENTORY = 25;
    static final int STOCK_COLUMNS = 9, STOCK_ROWS = 5, SLOT_SIZE = 18;
    static final int PLAYER_SLOTS_X = 68, PLAYER_SLOTS_Y = 156, PLAYER_HOTBAR_Y = 214;
    static final int CRAFT_SLOTS_X = 192, CRAFT_SLOTS_Y = 58, CRAFT_RESULT_X = 267, CRAFT_RESULT_Y = 76;
    static final int TICKER_PACKAGE_SLOTS = 18, INSTANT_ITEM_LIMIT = 10;
    static final int TICKER_INVENTORY_X = 66, TICKER_BUFFER_Y = 118, TICKER_BAG_Y = 176, TICKER_HOTBAR_Y = 234;
    static final int ROUTER_BUFFER_TAB = 4;
    static final int BEACON_SELF = 0xFFFFD468, BEACON_BOTH = 0xFF9CFFAB, BEACON_SEND = 0xFF83C9FF,
            BEACON_RECEIVE = 0xFFFF9696, BEACON_ISOLATED = 0xFFC0C7CC, BEACON_OFFLINE = 0xFF7E8A91;
    private static final int PAGE_SIZE = STOCK_COLUMNS * STOCK_ROWS;

    record Row(String label, UUID id, ItemStack stack, FluidStack fluid, long count, Vec3 point, int color,
               boolean infinite, long priming) {
        Row(String label, UUID id, ItemStack stack, FluidStack fluid, long count, Vec3 point, int color) {
            this(label, id, stack, fluid, count, point, color, false, 0);
        }
    }
    record StockSnapshot(UUID server, List<Row> rows) {
        Row row(UUID selectedServer, int index) {
            return server.equals(selectedServer) && index >= 0 && index < rows.size() ? rows.get(index) : null;
        }
    }

    final Mode mode;
    CompoundTag clientView = new CompoundTag();
    private final ServerPlayer player;
    private final NetworkNode node;
    private final Supplier<ItemStack> portableStack;
    private final UUID portable;
    private final SimpleContainer grid;
    private final SimpleContainer result = new SimpleContainer(1);
    private List<Row> rows = List.of();
    private final LinkedHashMap<Integer, StockSnapshot> stockSnapshots = new LinkedHashMap<>();
    private int tab;
    private int page;
    private int revision;
    private String filter = "";
    private final TerminalStock.Search stockSearch = new TerminalStock.Search();
    private TerminalStock.Sort stockSort = TerminalStock.Sort.NAME;
    private boolean stockDescending;
    private final Map<String, String> translatedStockNames = new HashMap<>();
    private Set<String> requestedStockNames = Set.of();
    private String dimension;
    private CompoundTag lastView = new CompoundTag();
    private long nextSync;
    private int commands;
    private long lastCommandTick;
    private List<ItemStack> lastCraftInput = List.of();
    private RecipeHolder<CraftingRecipe> recipePreview;
    private ItemStack remoteCursor = ItemStack.EMPTY;
    private int remotePickupAction = -1;
    private UUID selectedRouter;
    private UUID selectedServer;
    private boolean awardedServerVisit;
    private String notice = "";
    private String organizeNotice = "";
    private long nextOrganizeTick;
    private long organizeNoticeUntil;
    private boolean accessPage;
    private boolean resolvingPlayer;
    private String accessNotice = "";
    private double[] viewport;
    private long beaconMapRevision = -1;
    private long beaconMapTick = Long.MIN_VALUE;
    private Set<UUID> outboundBeacons = Set.of();
    private Set<UUID> inboundBeacons = Set.of();
    private CraftBatch craftBatch;

    private static final class CraftBatch {
        final RecipeHolder<CraftingRecipe> recipe;
        final ItemStack output;
        final UUID server;
        final UUID router;
        int remaining;
        boolean filled;
        List<NetworkNode> path;

        CraftBatch(RecipeHolder<CraftingRecipe> recipe, ItemStack output, UUID server, UUID router, int remaining) {
            this.recipe = recipe;
            this.output = output;
            this.server = server;
            this.router = router;
            this.remaining = remaining;
        }
    }

    NetworkMenu(int id, Inventory inventory, RegistryFriendlyByteBuf buffer) {
        this(id, inventory, buffer.readEnum(Mode.class), null, null, null, null);
    }

    private NetworkMenu(int id, Inventory inventory, Mode mode, ServerPlayer player, NetworkNode node,
                        Supplier<ItemStack> portableStack, UUID portable) {
        super(NetworkContent.MENU.get(), id);
        this.mode = mode;
        this.player = player;
        this.node = node;
        this.portableStack = portableStack;
        this.portable = portable;
        if (player != null) {
            if (mode.hasPlayerInventory()) {
                stockSort = TerminalStock.savedSort(player);
                stockDescending = TerminalStock.savedDescending(player);
            }
            dimension = (node == null ? player.serverLevel() : node.level()).dimension().location().toString();
            if (mode == Mode.ROUTER) {
                tab = 2;
            }
            accessPage = mode.hasAccessSettings() && !mode.map() && node.settings().shared && !editable()
                    && !node.settings().listed(player.getUUID());
            if (node != null && mode.hasPlayerInventory()) {
                selectedRouter = node.settings().router;
                selectedServer = node.settings().destination;
            } else if (portableStack != null) {
                CompoundTag data = NodeAccess.itemData(portableItem());
                selectedRouter = NetworkNode.Settings.uuid(data, "LogisticsRouter");
                selectedServer = NetworkNode.Settings.uuid(data, "LogisticsServer");
            }
        }
        if (mode == Mode.CRAFTING) {
            grid = player == null ? new SimpleContainer(9) : world().draft(node == null ? portable : node.id(), player.getUUID());
        } else {
            grid = null;
        }
        if (mode.hasPlayerInventory()) {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 9; col++) {
                    addSlot(new Slot(inventory, col + row * 9 + 9, PLAYER_SLOTS_X + col * SLOT_SIZE, PLAYER_SLOTS_Y + row * SLOT_SIZE));
                }
            }
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(inventory, col, PLAYER_SLOTS_X + col * SLOT_SIZE, PLAYER_HOTBAR_Y));
            }
        }
        if (mode == Mode.TICKER) {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 9; col++) {
                    addSlot(new Slot(inventory, col + row * 9 + 9,
                            TICKER_INVENTORY_X + col * SLOT_SIZE, TICKER_BAG_Y + row * SLOT_SIZE));
                }
            }
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(inventory, col, TICKER_INVENTORY_X + col * SLOT_SIZE, TICKER_HOTBAR_Y));
            }
            var packages = node == null ? new ItemStackHandler(TICKER_PACKAGE_SLOTS) : ((PassiveNode) node).tickerInventory();
            for (int slot = 0; slot < TICKER_PACKAGE_SLOTS; slot++) {
                addSlot(new SlotItemHandler(packages, slot, TICKER_INVENTORY_X + slot % 9 * SLOT_SIZE,
                        TICKER_BUFFER_Y + slot / 9 * SLOT_SIZE) {
                    @Override public boolean isActive() { return !tickerMap(); }
                    @Override public boolean mayPlace(ItemStack stack) { return isActive() && PackageItem.isPackage(stack); }
                    @Override public boolean mayPickup(Player viewer) { return isActive() && super.mayPickup(viewer); }
                });
            }
        }
        if (grid != null) {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    addSlot(new Slot(grid, col + row * 3, CRAFT_SLOTS_X + col * SLOT_SIZE, CRAFT_SLOTS_Y + row * SLOT_SIZE) {
                        @Override public boolean mayPlace(ItemStack stack) { return !draftBusy(); }
                        @Override public boolean mayPickup(Player viewer) { return !draftBusy(); }
                    });
                }
            }
            addSlot(new Slot(result, 0, CRAFT_RESULT_X, CRAFT_RESULT_Y) {
                @Override public boolean mayPlace(ItemStack stack) { return false; }
                @Override public boolean mayPickup(Player player) { return false; }
            });
        }
    }

    static void open(ServerPlayer player, NetworkNode node) {
        Mode mode = switch (node.type().family) {
            case SERVER -> Mode.SERVER;
            case ROUTER -> Mode.ROUTER;
            case BEACON -> Mode.BEACON;
            case TERMINAL -> node.type() == DeviceType.CRAFTING_NETWORK_TERMINAL ? Mode.CRAFTING : Mode.TERMINAL;
            case TICKER -> Mode.TICKER;
            case ACCESS, BUS -> Mode.PORT;
        };
        if (mode != Mode.BEACON && !node.settings().accessible(player.getUUID())) {
            player.displayClientMessage(Component.translatable("logistics.denied").withStyle(ChatFormatting.RED), true);
            return;
        }
        player.openMenu(new SimpleMenuProvider((id, inventory, viewer) ->
                new NetworkMenu(id, inventory, mode, player, node, null, null), display(node)),
                data -> data.writeEnum(mode));
    }

    static void openPortable(ServerPlayer player, Supplier<ItemStack> currentStack) {
        ItemStack stack = currentStack.get();
        if (stack.getItem() instanceof PortableDeviceItem item) {
            UUID portableId = NodeAccess.portableId(stack);
            player.openMenu(new SimpleMenuProvider((id, inventory, viewer) ->
                    new NetworkMenu(id, inventory, item.mode, player, null, currentStack, portableId),
                    stack.getHoverName()), data -> data.writeEnum(item.mode));
        }
    }

    @Override
    public boolean stillValid(Player viewer) {
        if (player == null) {
            return true;
        }
        if (node != null) {
            return node.active() && player.serverLevel() == node.level()
                    && (mode == Mode.BEACON || node.settings().accessible(player.getUUID()))
                    && world().position(node).distanceToSqr(WorldPositions.project(player.level(), player.position())) <= 64;
        }
        return !portableItem().isEmpty();
    }

    private ItemStack portableItem() {
        ItemStack stack = portableStack.get();
        return stack.getItem() instanceof PortableDeviceItem item && item.mode == mode
                && portable.equals(NetworkNode.Settings.uuid(NodeAccess.itemData(stack), "LogisticsTerminal"))
                ? stack : ItemStack.EMPTY;
    }

    private NetworkWorld world() {
        return NetworkWorld.get(player.serverLevel());
    }

    @Override
    public void broadcastChanges() {
        if (player == null || !stillValid(player)) {
            super.broadcastChanges();
            return;
        }
        refreshRecipe();
        super.broadcastChanges();
        long time = player.serverLevel().getGameTime();
        if (time >= nextSync) {
            advanceCraft();
            nextSync = time + (mode == Mode.ROUTER && tab == ROUTER_BUFFER_TAB ? 1 : 10);
            sync();
        }
    }

    private void sync() {
        CompoundTag view = new CompoundTag();
        view.putInt("Tab", tab);
        view.putBoolean("AccessPage", accessPage);
        view.putString("Dimension", dimension);
        boolean routerMap = routerMap();
        if (routerMap) {
            Vec3 origin = node == null ? WorldPositions.project(player.level(), player.position()) : world().position(node);
            view.putDouble("RouterOriginX", origin.x);
            view.putDouble("RouterOriginZ", origin.z);
            view.putString("RouterDimension", (node == null ? player.serverLevel() : node.level()).dimension().location().toString());
        }
        if (mode.map() && node.level().dimension().location().toString().equals(dimension)) {
            Vec3 origin = world().position(node);
            view.putDouble("OriginX", origin.x);
            view.putDouble("OriginZ", origin.z);
        }
        if (node != null) {
            view.putBoolean("Online", node.online());
            view.putBoolean("Editable", editable());
            view.putBoolean("Shared", node.settings().shared);
            view.putBoolean("Accepting", node.settings().accepting);
            view.putString("Name", node.settings().name);
            view.putString("Address", node.settings().address);
            if (mode == Mode.TICKER) {
                view.putBoolean("RegexIntercept", ((PassiveNode) node).tickerAddress().regex() != null);
                view.putString("Notice", notice);
            }
            if (mode.hasAccessSettings()) {
                view.putString("BlockName", node.entity().getBlockState().getBlock().getDescriptionId());
                view.putBoolean("CanJoin", node.settings().shared && !node.settings().listed(player.getUUID()));
                view.putBoolean("Listed", node.settings().listed(player.getUUID()));
                view.putBoolean("ResolvingPlayer", resolvingPlayer);
                view.putString("AccessNotice", accessNotice);
            }
            if (node instanceof PoweredNode powered) {
                view.putFloat("RPM", Math.abs(powered.getSpeed()));
                view.putBoolean("Overstress", powered.isOverStressed());
                if (mode == Mode.BEACON) {
                    view.putBoolean("BeamHidden", powered.beamHidden());
                }
            }
            NetworkNode router = world().node(node.settings().router);
            NetworkNode target = world().node(node.settings().destination);
            view.putString("Router", router == null ? "" : display(router).getString());
            view.putString("Target", target == null ? "" : display(target).getString());
            if (mode == Mode.TICKER) {
                view.putBoolean("RouterBound", node.settings().router != null);
                view.putBoolean("NetworkConnected", !Routes.tickerRouters(world(), node).isEmpty());
            }
            if (mode == Mode.SERVER || mode == Mode.ROUTER) {
                boolean connected = mode == Mode.ROUTER ? Routes.canBind(world(), node, router)
                        : Routes.access(world(), node) != null;
                view.putBoolean("NetworkConnected", connected);
            }
            if (mode == Mode.SERVER) {
                view.putBoolean("SupportsItems", node.type().items);
                view.putBoolean("SupportsFluids", node.type().fluids);
                view.putInt("InfiniteItemLimit", node.settings().infiniteItemLimit);
                view.putInt("InfiniteFluidLimit", node.settings().infiniteFluidLimit);
                if (tab == 0 && !accessPage && node.online()) {
                    view.putBoolean("CanOrganize", true);
                    var capacity = world().storage.capacity(node);
                    if (node.type().items) {
                        syncItemCapacity(view, capacity.items());
                    }
                    if (node.type().fluids) {
                        syncFluidCapacity(view, capacity.fluids());
                    }
                }
            }
            if (mode == Mode.ROUTER && tab == ROUTER_BUFFER_TAB) {
                view.putInt("BufferUsed", world().transfers.routerUsed(node));
                view.putInt("BufferCapacity", node.type().capacity);
            }
        }
        NetworkNode stockServer = null;
        if (mode.hasPlayerInventory()) {
            NetworkNode router = router();
            NetworkNode server = terminalServer();
            var frozen = server == null && tab == 0 ? world().frozenServer(selectedServer) : null;
            stockServer = canViewFrozenServer(frozen, router) ? frozen : server;
            view.putBoolean("Online", server != null);
            view.putBoolean("ServerUnavailable", selectedServer != null && server == null);
            view.putBoolean("ReadOnly", stockServer instanceof NetworkRecord);
            view.putString("Router", router == null ? "" : display(router).getString());
            view.putString("Target", stockServer == null ? "" : display(stockServer).getString());
            var incoming = world().transfers.progress(player.getUUID(), false);
            var outgoing = world().transfers.progress(player.getUUID(), true);
            view.putInt("Receiving", incoming.pending());
            view.putInt("Sending", outgoing.pending());
            view.putInt("ReceiveProgress", (int) Math.round(incoming.completed() * 100));
            view.putInt("SendProgress", (int) Math.round(outgoing.completed() * 100));
            view.putLong("ReceiveDelivered", incoming.deliveredAt());
            view.putLong("SendDelivered", outgoing.deliveredAt());
            view.putBoolean("DraftPending", draftBusy());
            view.putBoolean("RemoteCursor", canNetworkDrag());
            view.putString("Notice", notice);
            view.putInt("StockSort", stockSort.ordinal());
            view.putBoolean("StockDescending", stockDescending);
            if (tab == 0 && server != null) {
                if (!awardedServerVisit) {
                    NetworkAdvancements.visitServer(player, node == null);
                    awardedServerVisit = true;
                }
                var capacity = world().storage.capacity(server);
                view.putBoolean("ItemCapacityShown", server.type().items);
                view.putBoolean("FluidCapacityShown", server.type().fluids);
                syncItemCapacity(view, capacity.items());
                syncFluidCapacity(view, capacity.fluids());
                view.putBoolean("CanOrganize", true);
            }
        }
        if (player.serverLevel().getGameTime() < organizeNoticeUntil) {
            view.putString("OrganizeNotice", organizeNotice);
        }
        List<Row> candidates = collect(stockServer);
        boolean terminalStock = mode.hasPlayerInventory() && tab == 0;
        boolean filterable = !mode.map() || tab != 0;
        if (terminalStock) {
            var names = new LinkedHashSet<String>();
            var entries = candidates.stream().map(row -> TerminalStock.entry(row, translatedStockNames, key -> {
                if (key.length() <= NetworkPackets.TRANSLATION_KEY_LENGTH && names.size() < NetworkPackets.TRANSLATION_BATCH
                        && translatedStockNames.size() + names.size() < 16384) {
                    names.add(key);
                }
            })).toList();
            requestedStockNames = names;
            if (!names.isEmpty()) {
                var keys = new ListTag();
                names.forEach(key -> keys.add(StringTag.valueOf(key)));
                view.put("NameKeys", keys);
            }
            candidates = TerminalStock.arrange(entries, stockSearch, stockSort, stockDescending);
        } else if (filterable && !filter.isBlank()) {
            String pattern = filter.toLowerCase(Locale.ROOT);
            candidates = candidates.stream().filter(row -> row.label.toLowerCase(Locale.ROOT).contains(pattern)).toList();
        }
        int pageSize = mode.map() && tab == 0 || routerMap ? 128 : PAGE_SIZE;
        page = Math.clamp(page, 0, Math.max(0, (candidates.size() - 1) / pageSize));
        int start = page * pageSize;
        List<Row> updated = candidates.subList(start, Math.min(start + pageSize, candidates.size()));
        if (!sameRows(rows, updated)) {
            revision++;
        }
        rows = updated;
        if (terminalStock && view.getBoolean("Online")) {
            stockSnapshots.put(revision, new StockSnapshot(selectedServer, rows));
            if (stockSnapshots.size() > 64) {
                stockSnapshots.pollFirstEntry();
            }
        } else if (terminalStock && !stockSnapshots.isEmpty()) {
            stockSnapshots.clear();
            revision++;
        }
        view.putInt("Page", page);
        view.putBoolean("More", start + rows.size() < candidates.size());
        ListTag list = new ListTag();
        for (Row row : rows) {
            CompoundTag entry = new CompoundTag();
            entry.putString("Label", row.label);
            entry.putLong("Count", row.count);
            if (row.infinite) {
                entry.putBoolean("Infinite", true);
            }
            if (row.priming > 0) {
                entry.putLong("Priming", row.priming);
            }
            if (accessPage && row.id != null) {
                entry.putString("PlayerId", row.id.toString());
                entry.putBoolean("Owner", row.id.equals(node.settings().owner));
            }
            if (!row.stack.isEmpty()) {
                entry.put("Stack", row.stack.save(player.registryAccess()));
            }
            if (!row.fluid.isEmpty()) {
                entry.put("Fluid", row.fluid.save(player.registryAccess()));
            }
            if (row.point != null) {
                entry.putDouble("X", row.point.x);
                entry.putDouble("Y", row.point.y);
                entry.putDouble("Z", row.point.z);
                entry.putInt("Color", row.color);
            }
            if (routerMap) {
                NetworkNode candidate = world().node(row.id);
                if (candidate != null) {
                    entry.putString("Type", blockName(candidate));
                    entry.putBoolean("GlobalRange", Double.isInfinite(candidate.type().range));
                    entry.putDouble("Range", candidate.type().range);
                    entry.putBoolean("Beacon", candidate.type().family == DeviceType.Family.BEACON);
                    entry.putUUID("DeviceId", candidate.id());
                    entry.putBoolean("Connectable", canPickNetwork(candidate));
                    entry.putString("DeviceDimension", candidate.level().dimension().location().toString());
                    UUID current = mode.hasPlayerInventory() ? selectedRouter : node.settings().router;
                    entry.putBoolean("Connected", candidate.id().equals(current));
                }
            }
            if (mode.map() && tab == 0 && !accessPage && row.id != null) {
                entry.putUUID("DeviceId", row.id);
                NetworkNode beacon = world().node(row.id);
                var known = world().knownBeacons().get(row.id);
                DeviceType type = beacon == null ? (known == null ? null : known.type()) : beacon.type();
                if (type != null) {
                    entry.putBoolean("GlobalRange", Double.isInfinite(type.range));
                    entry.putDouble("Range", type.range);
                }
            }
            list.add(entry);
        }
        view.put("Rows", list);
        view.putInt("Revision", revision);
        if (!view.equals(lastView)) {
            lastView = view.copy();
            PacketDistributor.sendToPlayer(player, new NetworkPackets.View(containerId, view));
        }
    }

    private static boolean sameRows(List<Row> old, List<Row> updated) {
        if (old.size() != updated.size()) {
            return false;
        }
        for (int i = 0; i < old.size(); i++) {
            Row a = old.get(i);
            Row b = updated.get(i);
            if (!java.util.Objects.equals(a.id, b.id) || !a.label.equals(b.label)
                    || !ItemStack.isSameItemSameComponents(a.stack, b.stack) || !FluidStack.isSameFluidSameComponents(a.fluid, b.fluid)) {
                return false;
            }
        }
        return true;
    }

    private List<Row> collect(NetworkNode stockServer) {
        if (accessPage) {
            return whitelistRows();
        }
        return switch (mode) {
            case SERVER -> switch (tab) {
                case 1 -> networkChoices(DeviceType.Family.ROUTER);
                default -> mixedStock(node);
            };
            case TERMINAL, CRAFTING -> switch (tab) {
                case 1 -> networkChoices(DeviceType.Family.ROUTER);
                case 2 -> serverChoices();
                default -> mixedStock(stockServer);
            };
            case ROUTER -> switch (tab) {
                case 1 -> networkChoices(DeviceType.Family.ROUTER);
                case 2 -> members(node.id());
                case 3 -> uplinkBeacons();
                case ROUTER_BUFFER_TAB -> bufferRows();
                default -> members(node.settings().router);
            };
            case BEACON -> mapRows();
            case TICKER -> tab == 1 ? networkChoices(DeviceType.Family.ROUTER) : List.of();
            case PORT -> List.of();
        };
    }

    private List<Row> bufferRows() {
        return world().transfers.routerBuffer(node).stream().map(entry -> {
            ItemStack item = entry.item();
            FluidStack fluid = entry.fluid();
            return fluid.isEmpty()
                    ? new Row(item.getHoverName().getString(), entry.id(), item, FluidStack.EMPTY, entry.count(), null, 0)
                    : new Row(fluid.getHoverName().getString(), entry.id(), ItemStack.EMPTY, fluid.copyWithAmount(1),
                            entry.count(), null, 0);
        }).toList();
    }

    private List<Row> mixedStock(NetworkNode server) {
        if (server == null) {
            return List.of();
        }
        NetworkRecord.Stock stock = server instanceof NetworkRecord saved ? saved.stock()
                : new NetworkRecord.Stock(world().storage.stock(server), world().storage.fluids(server));
        if (server instanceof PoweredNode powered && powered.online()) {
            world().rememberServer(powered, stock);
        }
        List<Row> rows = new ArrayList<>();
        var pending = mode.hasPlayerInventory() && !(server instanceof NetworkRecord)
                ? world().transfers.pendingWithdrawals(server.id(), player.getUUID()) : new LinkedHashMap<StorageNetwork.StackKey, Long>();
        for (var item : stock.items()) {
            Long inTransit = pending.remove(new StorageNetwork.StackKey(item.stack()));
            long count = item.infinite() || inTransit == null ? item.count() : item.count() + inTransit;
            rows.add(new Row(item.stack().getHoverName().getString(), null, item.stack(), FluidStack.EMPTY,
                    count, null, 0, item.infinite(), 0));
        }
        pending.forEach((item, count) -> rows.add(new Row(item.stack().getHoverName().getString(), null,
                item.stack(), FluidStack.EMPTY, count, null, 0)));
        rows.sort(Comparator.comparing(Row::label));
        for (var fluid : stock.fluids()) {
            rows.add(new Row(fluid.stack().getHoverName().getString(), null, ItemStack.EMPTY, fluid.stack(),
                    fluid.count(), null, 0, fluid.infinite(), fluid.priming()));
        }
        return rows;
    }

    private List<Row> networkChoices(DeviceType.Family family) {
        var choices = new ArrayList<Row>();
        ServerLevel level = node == null ? player.serverLevel() : node.level();
        Vec3 point = node == null ? WorldPositions.project(player.level(), player.position()) : world().position(node);
        for (NetworkNode candidate : world().nodes(family)) {
            if (family == DeviceType.Family.BEACON && !candidate.type().visibleBeacon()) {
                continue;
            }
            if (candidate != node && candidate.settings().accessible(player.getUUID())) {
                int color = family == DeviceType.Family.ROUTER ? routerColor(candidate.type()) : BEACON_BOTH;
                choices.add(new Row(display(candidate).getString(), candidate.id(), ItemStack.EMPTY, FluidStack.EMPTY,
                        0, world().position(candidate), color));
            }
        }
        choices.sort(Comparator.comparing((Row row) -> world().node(row.id).level() != level)
                .thenComparing(row -> world().node(row.id).level().dimension().location())
                .thenComparingDouble(row -> row.point.distanceToSqr(point)).thenComparing(Row::id));
        return choices;
    }

    private List<Row> uplinkBeacons() {
        return networkChoices(DeviceType.Family.BEACON);
    }

    private boolean routerMap() {
        return !accessPage && (tab == 1 && !mode.map() && mode != Mode.PORT
                || mode == Mode.ROUTER && tab == 3);
    }

    boolean tickerMap() {
        return mode == Mode.TICKER && (player == null ? clientView.getInt("Tab") : tab) == 1;
    }

    private boolean canPickNetwork(NetworkNode candidate) {
        if (node != null && !editable()) {
            return false;
        }
        if (mode == Mode.TICKER) {
            return Routes.tickerCanUseRouter(node, candidate);
        }
        return mode == Mode.ROUTER ? Routes.canBind(world(), node, candidate)
                : Routes.covers(candidate, node == null ? player.serverLevel() : node.level(),
                        node == null ? WorldPositions.project(player.level(), player.position()) : node.location());
    }

    private static int routerColor(DeviceType type) {
        return switch (type) {
            case ANDESITE_ROUTER -> 0xFFAABDC8;
            case COPPER_ROUTER -> 0xFFF59C63;
            case BRASS_ROUTER -> 0xFFFFD871;
            case BEACON_ROUTER -> 0xFF71D9C7;
            case DIMENSIONAL_ROUTER -> 0xFFC8A0FF;
            default -> 0xFFECE0C9;
        };
    }

    private List<Row> members(UUID parent) {
        if (parent == null) {
            return List.of();
        }
        NetworkNode parentNode = world().node(parent);
        if (parentNode != null && !parentNode.settings().accessible(player.getUUID())) {
            return List.of();
        }
        var entries = new ArrayList<Row>();
        for (DeviceType.Family family : List.of(DeviceType.Family.ROUTER, DeviceType.Family.SERVER,
                DeviceType.Family.TERMINAL, DeviceType.Family.TICKER)) {
            for (NetworkNode candidate : world().nodes(family)) {
                if (parent.equals(candidate.settings().router) && candidate.settings().accessible(player.getUUID())) {
                    entries.add(device(candidate, ""));
                }
            }
        }
        return entries;
    }

    private List<Row> whitelistRows() {
        if (!editable()) {
            return List.of();
        }
        var settings = node.settings();
        var players = new LinkedHashMap<UUID, String>();
        if (settings.owner != null) {
            players.put(settings.owner, "");
        }
        players.putAll(settings.whitelist);
        return players.entrySet().stream().map(entry -> {
            String name = entry.getValue();
            if (name.isBlank()) {
                name = player.getServer().getProfileCache().get(entry.getKey())
                        .map(com.mojang.authlib.GameProfile::getName).orElse(entry.getKey().toString());
            }
            return new Row(name, entry.getKey(), ItemStack.EMPTY, FluidStack.EMPTY, 0, null, 0);
        }).toList();
    }

    private List<Row> serverChoices() {
        var router = router();
        if (router == null) {
            return List.of();
        }
        var network = world();
        var servers = new ArrayList<Row>();
        network.nodes(DeviceType.Family.SERVER).stream().filter(this::canUseServer).map(server -> device(server, "")).forEach(servers::add);
        network.frozenServers().stream().filter(server -> canViewFrozenServer(server, router))
                .map(server -> device(server, "")).forEach(servers::add);
        return servers;
    }

    private List<Row> mapRows() {
        if (tab == 1) {
            var dimensions = new ArrayList<Row>();
            for (ServerLevel level : player.getServer().getAllLevels()) {
                dimensions.add(new Row(level.dimension().location().toString(), null, ItemStack.EMPTY, FluidStack.EMPTY, 0, null, 0));
            }
            return dimensions;
        }
        var visible = new ArrayList<Row>();
        NetworkWorld network = world();
        long now = player.serverLevel().getGameTime();
        if (beaconMapRevision != network.revision() || beaconMapTick != now && network.hasMovingBeacons()) {
            outboundBeacons = Routes.beaconReachable(network, node, false);
            inboundBeacons = Routes.beaconReachable(network, node, true);
            beaconMapRevision = network.revision();
            beaconMapTick = now;
        }
        for (NetworkNode beacon : network.nodes(DeviceType.Family.BEACON)) {
            if (!beacon.type().visibleBeacon() || !beacon.level().dimension().location().toString().equals(dimension)) {
                continue;
            }
            Vec3 position = network.position(beacon);
            if (!inViewport(position)) {
                continue;
            }
            boolean sends = outboundBeacons.contains(beacon.id());
            boolean receives = inboundBeacons.contains(beacon.id());
            int color = beacon.id().equals(node.id()) ? BEACON_SELF : !beacon.online() ? BEACON_OFFLINE
                    : sends && receives ? BEACON_BOTH : sends ? BEACON_SEND
                    : receives ? BEACON_RECEIVE : BEACON_ISOLATED;
            visible.add(new Row(display(beacon).getString(), beacon.id(), ItemStack.EMPTY, FluidStack.EMPTY,
                    beacon.online() ? 1 : 0, position, color));
        }
        network.knownBeacons().forEach((id, beacon) -> {
            if (beacon.type() != null && beacon.type().visibleBeacon() && network.node(id) == null
                    && beacon.dimension().equals(dimension) && inViewport(beacon.position())) {
                visible.add(new Row(beacon.label(), id, ItemStack.EMPTY, FluidStack.EMPTY, 0, beacon.position(), BEACON_OFFLINE));
            }
        });
        return visible.stream().sorted(Comparator.comparing((Row row) -> row.color != BEACON_SELF)
                .thenComparing(Row::label).thenComparing(Row::id)).toList();
    }

    private boolean inViewport(Vec3 point) {
        return viewport == null || Math.abs(point.x - viewport[0]) <= viewport[2] && Math.abs(point.z - viewport[1]) <= viewport[3];
    }

    private NetworkNode router() {
        NetworkNode router = world().node(selectedRouter);
        return router != null && router.settings().accessible(player.getUUID()) && Routes.covers(router, node == null ? player.serverLevel() : node.level(), node == null
                ? WorldPositions.project(player.level(), player.position()) : world().position(node)) ? router : null;
    }

    private boolean canUseServer(NetworkNode server) {
        NetworkNode router = router();
        if (router == null || server == null || server instanceof NetworkRecord || server.type().family != DeviceType.Family.SERVER
                || !server.online() || !server.settings().accessible(player.getUUID())) {
            return false;
        }
        var terminal = Transfers.Endpoint.player(player, router, node);
        var endpoint = Transfers.Endpoint.node(server);
        return world().transfers.connected(terminal, endpoint, player.serverLevel());
    }

    private NetworkNode terminalServer() {
        NetworkNode server = world().node(selectedServer);
        return canUseServer(server) ? server : null;
    }

    private boolean canViewFrozenServer(NetworkRecord server, NetworkNode router) {
        return server != null && router != null && world().transfers.canRead(Transfers.Endpoint.player(player, router, node),
                server, player.serverLevel());
    }

    private boolean editable() {
        return node != null && node.settings().editable(player.getUUID());
    }

    static Component display(NetworkNode node) {
        String name = node.type().family == DeviceType.Family.TICKER ? node.settings().address : node.settings().name;
        return name.isBlank() ? Component.translatable(blockName(node)) : Component.literal(name);
    }

    private static String blockName(NetworkNode node) {
        return node instanceof NetworkRecord ? "block.create_network_logistics." + node.type().id
                : node.entity().getBlockState().getBlock().getDescriptionId();
    }

    private static Row device(NetworkNode node, String suffix) {
        return new Row(display(node).getString() + suffix + " (" + node.pos().getX() + ", " + node.pos().getY() + ", "
                + node.pos().getZ() + ")", node.id(), ItemStack.EMPTY, FluidStack.EMPTY, 0, null, 0);
    }

    void command(NetworkPackets.Command packet) {
        long time = player.serverLevel().getGameTime();
        if (time != lastCommandTick) {
            commands = 0;
            lastCommandTick = time;
        }
        if (++commands > 32) {
            return;
        }
        if (mode == Mode.TICKER && switch (packet.operation()) {
            case TAB, PAGE, ROW, EDIT, TOGGLE -> false;
            default -> true;
        }) {
            return;
        }
        if (accessPage && switch (packet.operation()) {
            case ACCESS_PAGE, ACCESS_MODE, ACCESS_ADD, ACCESS_REMOVE, ACCESS_JOIN, PAGE -> false;
            default -> true;
        }) {
            return;
        }
        switch (packet.operation()) {
            case TAB -> {
                int lastTab = switch (mode) {
                    case ROUTER -> ROUTER_BUFFER_TAB;
                    case SERVER, BEACON, TICKER -> 1;
                    default -> 2;
                };
                tab = Math.clamp(packet.row(), 0, lastTab);
                if (mode.hasAccessSettings() || mode.hasPlayerInventory() || mode.map()) {
                    filter = "";
                }
                page = 0;
            }
            case PAGE -> page = Math.clamp(page + Integer.signum(packet.row()), 0, 1024);
            case FILTER -> {
                if (mode.hasPlayerInventory() && tab == 0) {
                    stockSearch.setQuery(packet.value());
                } else {
                    filter = packet.value();
                }
                page = 0;
            }
            case SORT_STOCK -> {
                TerminalStock.Sort[] values = TerminalStock.Sort.values();
                if (mode.hasPlayerInventory() && tab == 0 && packet.row() >= 0 && packet.row() < values.length) {
                    stockSort = values[packet.row()];
                    stockDescending = "descending".equals(packet.value());
                    TerminalStock.saveSort(player, stockSort, stockDescending);
                    page = 0;
                }
            }
            case ROW, SHIFT_ROW, OTHER_ROW -> {
                if (mode.hasPlayerInventory() && tab == 0) {
                    Row row = terminalStockRow(packet);
                    if (row != null) {
                        select(row, packet.operation());
                    }
                } else if (packet.revision() == revision && packet.row() >= 0 && packet.row() < rows.size()) {
                    select(rows.get(packet.row()), packet.operation());
                }
            }
            case EDIT -> edit(packet.value(), packet.row());
            case SET_SUPPLY_LIMIT -> setSupplyLimit(packet.value(), packet.row());
            case TOGGLE -> toggle(packet.row());
            case TOGGLE_BEACON_BEAM -> {
                if (mode == Mode.BEACON && editable() && node instanceof PoweredNode beacon) {
                    beacon.toggleBeam();
                }
            }
            case ACCESS_PAGE -> showAccess(packet.row() != 0);
            case ACCESS_MODE -> {
                if (accessPage && editable()) {
                    node.settings().shared = packet.row() == 2 ? !node.settings().shared : packet.row() == 1;
                    node.changed();
                }
            }
            case ACCESS_JOIN -> {
                if (accessPage && (node.settings().shared || editable()) && !node.settings().listed(player.getUUID())) {
                    addToWhitelist(player.getUUID(), player.getGameProfile().getName());
                }
            }
            case ACCESS_ADD -> {
                if (accessPage && editable() && !resolvingPlayer) {
                    addPlayerId(packet.value().strip());
                }
            }
            case ACCESS_REMOVE -> {
                if (accessPage && editable() && packet.revision() == revision && packet.row() >= 0 && packet.row() < rows.size()) {
                    UUID id = rows.get(packet.row()).id;
                    if (!id.equals(node.settings().owner) && node.settings().whitelist.remove(id) != null) {
                        accessNotice = "";
                        node.changed();
                    }
                }
            }
            case DEPOSIT -> {
                int action = packet.row();
                if (mode.hasPlayerInventory() && tab == 0 && (action == ROW || action == OTHER_ROW)
                        && (action != OTHER_ROW || !handleFluidDeposit())) {
                    depositCarried();
                }
            }
            case WITHDRAW_BATCH -> {
                if (mode.hasPlayerInventory() && tab == 0) {
                    Row row = terminalStockRow(packet);
                    if (row != null && !row.stack.isEmpty()) {
                        withdrawBatch(row.stack);
                    }
                }
            }
            case WITHDRAW_WHEEL -> {
                if (mode.hasPlayerInventory() && tab == 0) {
                    Row row = terminalStockRow(packet);
                    Integer count = com.google.common.primitives.Ints.tryParse(packet.value());
                    if (row != null && !row.stack.isEmpty() && count != null && count > 0) {
                        withdraw(row.stack, OTHER_ROW, Math.min(count, INSTANT_ITEM_LIMIT));
                    }
                }
            }
            case ORGANIZE_STORAGE -> organizeStorage(time);
            case CRAFT_DRAG -> fillDraggedSlots(packet.row());
            case CRAFT -> craft(packet.row());
            case DEPOSIT_INVENTORY -> depositInventory(packet.row(), "all".equals(packet.value()));
            case CLAIM -> {
                world().transfers.claim(player);
                setCarried(world().transfers.claimFluid(player, getCarried()));
            }
            case FILL_RECIPE -> {
                ResourceLocation id = ResourceLocation.tryParse(packet.value());
                var recipe = id == null ? null : player.serverLevel().getRecipeManager().byKey(id).orElse(null);
                if (recipe != null && recipe.value() instanceof CraftingRecipe crafting
                        && fillRecipe(crafting, packet.row() != 0, true) == Fill.FAILED) {
                    notice = "logistics.jei.missing_material";
                }
            }
            case VIEWPORT -> {
                if (mode.map() && tab == 0) {
                    String[] values = packet.value().split(",");
                    if (values.length == 4) {
                        try {
                            double[] parsed = java.util.Arrays.stream(values).mapToDouble(Double::parseDouble).toArray();
                            if (java.util.Arrays.stream(parsed).allMatch(Double::isFinite)
                                    && Math.abs(parsed[0]) <= 31_000_000 && Math.abs(parsed[1]) <= 31_000_000
                                    && parsed[2] > 0 && parsed[3] > 0 && parsed[2] <= 16_000 && parsed[3] <= 16_000) {
                                viewport = parsed;
                                page = 0;
                            }
                        } catch (NumberFormatException ignored) {
                            // A malformed viewport leaves the last valid query unchanged.
                        }
                    }
                }
            }
            default -> { return; }
        }
        super.broadcastChanges();
        sync();
    }

    private Row terminalStockRow(NetworkPackets.Command packet) {
        if (terminalServer() == null) {
            return null;
        }
        StockSnapshot snapshot = stockSnapshots.get(packet.revision());
        return snapshot == null ? null : snapshot.row(selectedServer, packet.row());
    }

    private void organizeStorage(long time) {
        if (tab != 0 || time < nextOrganizeTick) {
            return;
        }
        NetworkNode server = mode == Mode.SERVER ? node : mode.hasPlayerInventory() ? terminalServer() : null;
        if (server != null && server.online()) {
            nextOrganizeTick = time + 10;
            organizeNoticeUntil = time + 60;
            organizeNotice = switch (world().storage.organize(server, player.getUUID())) {
                case ORGANIZED -> "organized_storage";
                case PARTIAL -> "organized_storage_partial";
                case UNCHANGED -> "organized_storage_unchanged";
                case NO_LAYOUT -> "organized_storage_no_layout";
                case RECOVERED -> "organized_storage_recovered";
                case UNVERIFIED -> "organized_storage_unverified";
            };
        }
    }

    private static void syncFluidCapacity(CompoundTag view, StorageNetwork.FluidCapacity capacity) {
        view.putLong("FluidUsed", capacity.used());
        view.putLong("FluidCapacity", capacity.limit());
        view.putLong("EmptyFluidSlots", capacity.emptySlots());
        view.putLong("FluidSlots", capacity.slots());
    }

    private static void syncItemCapacity(CompoundTag view, StorageNetwork.ItemCapacity capacity) {
        view.putLong("ItemsUsed", capacity.used());
        view.putLong("ItemCapacity", capacity.limit());
        view.putLong("EmptyItemSlots", capacity.emptySlots());
        view.putLong("ItemSlots", capacity.slots());
    }

    private void showAccess(boolean open) {
        if (mode.hasAccessSettings() && accessPage != open) {
            accessPage = open;
            accessNotice = "";
            filter = "";
            page = 0;
            revision++;
        }
    }

    private void addPlayerId(String value) {
        if (value.isBlank()) {
            return;
        }
        if (value.length() == 36) {
            try {
                UUID id = UUID.fromString(value);
                addToWhitelist(id, "");
                return;
            } catch (IllegalArgumentException ignored) {
                // Continue with the player-name validation below.
            }
        }
        if (value.length() > 16 || value.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            accessNotice = "logistics.gui.player_not_found";
            return;
        }
        var online = player.getServer().getPlayerList().getPlayerByName(value);
        if (online != null) {
            addToWhitelist(online.getUUID(), online.getGameProfile().getName());
            return;
        }
        accessNotice = "";
        resolvingPlayer = true;
        var server = player.getServer();
        server.getProfileCache().getAsync(value).whenCompleteAsync((profile, error) -> {
            resolvingPlayer = false;
            if (player.containerMenu != this || !accessPage || !stillValid(player) || !editable()) {
                return;
            }
            if (error == null && profile.isPresent()) {
                addToWhitelist(profile.get().getId(), profile.get().getName());
            } else {
                accessNotice = "logistics.gui.player_not_found";
            }
            sync();
        }, server);
    }

    private void addToWhitelist(UUID id, String name) {
        boolean enrolled = node.settings().listed(id);
        if (!enrolled) {
            node.settings().whitelist.put(id, name);
            node.changed();
        }
        accessNotice = enrolled ? "logistics.gui.already_listed" : "logistics.gui.player_added";
    }

    private void select(Row row, int action) {
        if (mode == Mode.ROUTER && tab == ROUTER_BUFFER_TAB) {
            takeFromRouter(row, action);
            return;
        }
        if (mode.map()) {
            if (tab == 1) {
                dimension = row.label;
                viewport = null;
                tab = 0;
                page = 0;
            }
            return;
        }
        if (mode.hasPlayerInventory() && row.id == null) {
            if (action == OTHER_ROW && handleFluidDeposit()) {
                return;
            }
            if (!row.stack.isEmpty()) {
                if (depositingWith(action, row.stack)) {
                    depositCarried();
                } else {
                    withdraw(row.stack, action);
                }
            } else if (!row.fluid.isEmpty() && row.count > 0 && (action != OTHER_ROW || getCarried().is(Items.BUCKET))) {
                withdrawFluid(row.fluid);
            }
            return;
        }
        NetworkNode target = world().node(row.id);
        if (target == null && mode.hasPlayerInventory() && tab == 2) {
            target = world().frozenServer(row.id);
        }
        if (target == null || !target.settings().accessible(player.getUUID())) {
            return;
        }
        if (routerMap() && !canPickNetwork(target)) {
            return;
        }
        if (mode.hasPlayerInventory()) {
            if (node != null && !editable()) {
                return;
            }
            if (tab == 1 && Routes.covers(target, node == null ? player.serverLevel() : node.level(), node == null
                    ? WorldPositions.project(player.level(), player.position()) : node.location())) {
                selectedRouter = target.id();
                tab = 2;
                filter = "";
                page = 0;
            } else if (tab == 2 && (target instanceof NetworkRecord saved ? canViewFrozenServer(saved, router()) : canUseServer(target))) {
                if (!target.id().equals(selectedServer)) {
                    stockSnapshots.clear();
                    revision++;
                }
                selectedServer = target.id();
                tab = 0;
                filter = "";
                page = 0;
            }
            saveSelection();
        } else if (editable()) {
            if (mode == Mode.ROUTER && (tab == 1 || tab == 3)) {
                Routes.bind(world(), node, target);
            } else if (tab == 1 && Routes.covers(target, node.level(), node.location())) {
                node.settings().router = target.id();
                node.changed();
            }
        }
    }

    private void takeFromRouter(Row row, int action) {
        ItemStack sample = row.stack;
        if (sample.isEmpty()) {
            return;
        }
        ItemStack carried = getCarried();
        int space = action == SHIFT_ROW ? CraftingPlanner.inventorySpace(player, sample)
                : carried.isEmpty() || ItemStack.isSameItemSameComponents(carried, sample)
                    ? sample.getMaxStackSize() - carried.getCount() : 0;
        int amount = action == OTHER_ROW ? Math.min(space, 1) : space;
        ItemStack taken = world().transfers.takeFromRouter(node, row.id, amount);
        if (taken.isEmpty()) {
            return;
        }
        if (action == SHIFT_ROW) {
            player.getInventory().add(taken);
            world().transfers.recover(player.getUUID(), taken);
        } else {
            setCarried(taken.copyWithCount(carried.getCount() + taken.getCount()));
        }
    }

    private void saveSelection() {
        if (node != null) {
            node.settings().router = selectedRouter;
            node.settings().destination = selectedServer;
            node.changed();
        } else {
            ItemStack stack = portableItem();
            if (stack.isEmpty()) {
                return;
            }
            CustomData.update(DataComponents.CUSTOM_DATA, stack, data -> {
                data.remove("LogisticsRouter");
                data.remove("LogisticsServer");
                NetworkNode.Settings.put(data, "LogisticsRouter", selectedRouter);
                NetworkNode.Settings.put(data, "LogisticsServer", selectedServer);
            });
        }
    }

    void terminalNames(Map<String, String> translations) {
        if (mode.hasPlayerInventory() && tab == 0 && !requestedStockNames.isEmpty()) {
            for (String key : requestedStockNames) {
                if (translations.containsKey(key)) {
                    translatedStockNames.put(key, translations.get(key));
                }
            }
            requestedStockNames = Set.of();
            nextSync = 0;
        }
    }

    private void setSupplyLimit(String value, int kind) {
        if (mode != Mode.SERVER || !editable()) {
            return;
        }
        try {
            int limit = Integer.parseInt(value.strip());
            if (limit < 0) {
                return;
            }
            if (kind == 0 && node.type().items && limit < com.simibubi.create.content.logistics.BigItemStack.INF) {
                node.settings().infiniteItemLimit = limit;
            } else if (kind == 1 && node.type().fluids) {
                node.settings().infiniteFluidLimit = limit;
            } else {
                return;
            }
            world().invalidateStorage();
            node.changed();
        } catch (NumberFormatException ignored) {
            // Keep the saved limit when the submitted value is invalid.
        }
    }

    private void edit(String value, int selection) {
        if (!editable()) {
            return;
        }
        String cleaned = value.strip().replaceAll("\\p{Cntrl}", "");
        if (mode == Mode.TICKER) {
            try {
                ((PassiveNode) node).configureTicker(cleaned, selection == 1);
                notice = "";
            } catch (java.util.regex.PatternSyntaxException ignored) {
                notice = "logistics.gui.ticker_invalid_regex";
            }
            return;
        }
        node.settings().name = cleaned;
        node.changed();
    }

    private void toggle(int selection) {
        if (!editable() || mode.hasAccessSettings()) {
            return;
        }
        if (mode == Mode.TICKER && selection == 1) {
            node.settings().accepting = !node.settings().accepting;
        } else if (tickerMap() && selection == 2) {
            node.settings().router = null;
        } else if (selection == 0 && mode != Mode.TICKER) {
            node.settings().shared = !node.settings().shared;
        }
        node.changed();
    }

    private boolean depositingWith(int action, ItemStack selected) {
        return shouldDeposit(action, selected, getCarried(), remoteCursor, remotePickupAction);
    }

    static boolean shouldDeposit(int action, ItemStack selected, ItemStack carried, ItemStack remoteCursor, int pickupAction) {
        return (action == ROW || action == OTHER_ROW) && !carried.isEmpty()
                && (pickupAction != action || !ItemStack.isSameItemSameComponents(carried, remoteCursor)
                || !selected.isEmpty() && !ItemStack.isSameItemSameComponents(carried, selected));
    }

    private void withdraw(ItemStack sample, int action) {
        withdraw(sample, action, 1);
    }

    private void withdraw(ItemStack sample, int action, int count) {
        var transfers = world().transfers;
        if (action == ROW && transfers.awaitingCursor(this)) {
            return;
        }
        NetworkNode server = terminalServer();
        NetworkNode router = router();
        if (server == null || router == null) {
            return;
        }
        Transfers.Endpoint source = Transfers.Endpoint.node(server);
        Transfers.Endpoint target = Transfers.Endpoint.player(player, router, node);
        List<NetworkNode> path = transfers.route(source, target, player.serverLevel());
        if (action != SHIFT_ROW) {
            int requested = Math.min(count, cursorRoom(getCarried(), sample));
            int available = world().storage.extract(server, sample, requested, true).getCount();
            if (available <= 0 || path.isEmpty()) {
                return;
            }
            if (!Transfers.immediateItems(path, sample, available)) {
                if (action != ROW) {
                    withdrawToInventory(server, source, target, path, transfers.projectedInventory(player), sample, available);
                } else if (transfers.canQueue(player.getUUID())) {
                    var extracted = world().storage.takeItems(server, sample, available, false);
                    if (!extracted.stack().isEmpty()
                            && !transfers.withdrawItems(source, target, extracted, path, player.serverLevel(), this)) {
                        restoreItems(server, extracted);
                    }
                }
                return;
            }
            var extracted = world().storage.takeItems(server, sample, available, false);
            if (!extracted.stack().isEmpty() && !receiveItemOnCursor(extracted.stack(), action)) {
                restoreItems(server, extracted);
            }
            return;
        }
        if (!path.isEmpty()) {
            withdrawToInventory(server, source, target, path, world().transfers.projectedInventory(player), sample, sample.getMaxStackSize());
        }
    }

    static int cursorRoom(ItemStack carried, ItemStack item) {
        if (carried.isEmpty()) {
            return item.getMaxStackSize();
        }
        return ItemStack.isSameItemSameComponents(carried, item) ? Math.max(0, item.getMaxStackSize() - carried.getCount()) : 0;
    }

    boolean receiveItemOnCursor(ItemStack item, int action) {
        var carried = getCarried();
        if (item.isEmpty() || item.getCount() > cursorRoom(carried, item)) {
            return false;
        }
        setCarried(item.copyWithCount(carried.getCount() + item.getCount()));
        remoteCursor = item.copyWithCount(1);
        remotePickupAction = action;
        return true;
    }

    private void withdrawBatch(ItemStack sample) {
        NetworkNode server = terminalServer();
        NetworkNode router = router();
        if (server == null || router == null) {
            return;
        }
        int units = server.type().capacity;
        if (units <= 0) {
            return;
        }
        var source = Transfers.Endpoint.node(server);
        var target = Transfers.Endpoint.player(player, router, node);
        var path = world().transfers.route(source, target, player.serverLevel());
        if (path.isEmpty()) {
            return;
        }
        long available = world().storage.stock(server).stream()
                .filter(stock -> ItemStack.isSameItemSameComponents(stock.stack(), sample))
                .mapToLong(StorageNetwork.Stock::count).findFirst().orElse(0);
        int limit = (int) Math.min(available, units * (long) sample.getMaxStackSize());
        if (limit > 0) {
            withdrawToInventory(server, source, target, path, world().transfers.projectedInventory(player), sample, limit);
        }
    }

    private int withdrawToInventory(NetworkNode server, Transfers.Endpoint source, Transfers.Endpoint target,
                                    List<NetworkNode> path, SimpleContainer projected, ItemStack sample, int limit) {
        int amount = Math.min(limit, CraftingPlanner.inventorySpace(projected.getItems(), sample));
        long available = world().storage.stock(server).stream().filter(entry -> ItemStack.isSameItemSameComponents(entry.stack(), sample))
                .mapToLong(StorageNetwork.Stock::count).findFirst().orElse(0);
        amount = (int) Math.min(amount, available);
        if (Transfers.immediateItems(path, sample, amount)) {
            var extracted = world().storage.takeItems(server, sample, amount, false);
            ItemStack stack = extracted.stack();
            int received = stack.getCount();
            player.getInventory().add(stack);
            if (!extracted.virtual()) {
                world().transfers.recover(player.getUUID(), stack);
            }
            return received;
        }
        int taken = 0;
        while (taken < amount && world().transfers.canQueue(player.getUUID())) {
            var extracted = world().storage.takeItems(server, sample, Math.min(amount - taken, sample.getMaxStackSize()), false);
            ItemStack stack = extracted.stack();
            if (stack.isEmpty()) {
                break;
            }
            if (!world().transfers.withdrawItems(source, target, extracted, path, player.serverLevel(), null)) {
                restoreItems(server, extracted);
                break;
            }
            projected.addItem(stack.copy());
            taken += stack.getCount();
        }
        return taken;
    }

    private void restoreItems(NetworkNode server, Withdrawal<ItemStack> extracted) {
        if (!extracted.virtual()) {
            world().transfers.recover(player.getUUID(), world().storage.restoreItems(server, extracted.stack()));
        }
    }

    private void depositCarried() {
        ItemStack stack = getCarried();
        if (mode.hasPlayerInventory() && !stack.isEmpty()) {
            setCarried(deposit(stack));
            if (getCarried().isEmpty()) {
                clearRemoteCursor();
            }
        }
    }

    private void depositInventory(int index, boolean all) {
        if (!mode.hasPlayerInventory() || index < 0 || index >= 36 || !slots.get(index).hasItem()) {
            return;
        }
        var server = terminalServer();
        var router = router();
        if (server == null || router == null) {
            return;
        }
        var from = Transfers.Endpoint.player(player, router, node);
        var to = Transfers.Endpoint.node(server);
        var path = world().transfers.route(from, to, player.serverLevel());
        if (path.isEmpty()) {
            return;
        }
        var sample = slots.get(index).getItem().copyWithCount(1);
        var matching = all ? slots.subList(0, 36).stream().filter(slot -> ItemStack.isSameItemSameComponents(sample, slot.getItem())).toList()
                : List.of(slots.get(index));
        int count = matching.stream().mapToInt(slot -> slot.getItem().getCount()).sum();
        boolean buffered = !Transfers.immediateItems(path, sample, count);
        for (Slot slot : matching) {
            slot.set(deposit(server, from, to, path, slot.getItem(), buffered));
        }
    }

    private ItemStack deposit(ItemStack stack) {
        NetworkNode server = terminalServer();
        NetworkNode router = router();
        if (server == null || router == null || stack.isEmpty()) {
            return stack;
        }
        var from = Transfers.Endpoint.player(player, router, node);
        var to = Transfers.Endpoint.node(server);
        var path = world().transfers.route(from, to, player.serverLevel());
        return deposit(server, from, to, path, stack, false);
    }

    private ItemStack deposit(NetworkNode server, Transfers.Endpoint from, Transfers.Endpoint to, List<NetworkNode> path,
                              ItemStack stack, boolean buffered) {
        if (path.isEmpty()) {
            return stack;
        }
        int accepted = world().storage.incomingSpace(server, stack, world().transfers.queuedFor(server.id(), stack));
        if (accepted <= 0) {
            return stack;
        }
        if (!buffered && Transfers.immediateItems(path, stack, accepted)) {
            ItemStack remaining = world().storage.insert(server, stack.copyWithCount(accepted), false);
            return stack.copyWithCount(stack.getCount() - accepted + remaining.getCount());
        }
        if (world().transfers.add(Transfers.Kind.ITEMS, from, to, player.getUUID(),
                stack.copyWithCount(accepted), FluidStack.EMPTY, path, player.serverLevel())) {
            return stack.copyWithCount(stack.getCount() - accepted);
        }
        return stack;
    }

    private boolean handleFluidDeposit() {
        ItemStack carried = getCarried();
        if (carried.isEmpty()) {
            return false;
        }
        var container = carried.copyWithCount(1).getCapability(Capabilities.FluidHandler.ITEM);
        if (container == null) {
            return false;
        }
        int bucket = FluidType.BUCKET_VOLUME;
        FluidStack available = container.drain(bucket, FluidAction.SIMULATE);
        if (available.isEmpty()) {
            for (int tank = 0; tank < container.getTanks(); tank++) {
                if (!container.getFluidInTank(tank).isEmpty()) {
                    return true;
                }
            }
            return false;
        }
        var transfers = world().transfers;
        var server = terminalServer();
        var router = router();
        if (available.getAmount() != bucket || server == null || router == null || !transfers.canQueue(player.getUUID())) {
            return true;
        }
        int requested = transfers.queuedFor(server.id(), available) + bucket;
        if (world().storage.fill(server, available.copyWithAmount(requested), FluidAction.SIMULATE) < requested) {
            return true;
        }
        var source = Transfers.Endpoint.player(player, router, node);
        var target = Transfers.Endpoint.node(server);
        var path = transfers.route(source, target, player.serverLevel());
        if (path.isEmpty()) {
            return true;
        }
        FluidStack drained = drainFullBucket(container, available);
        if (drained.isEmpty() || !transfers.add(Transfers.Kind.FLUIDS, source, target, player.getUUID(), ItemStack.EMPTY,
                drained, path, player.serverLevel())) {
            return true;
        }
        ItemStack remainder = container.getContainer();
        if (carried.getCount() == 1) {
            setCarried(remainder);
        } else if (!ItemStack.isSameItemSameComponents(carried, remainder)) {
            setCarried(carried.copyWithCount(carried.getCount() - 1));
            player.getInventory().add(remainder);
            transfers.recover(player.getUUID(), remainder);
        }
        clearRemoteCursor();
        return true;
    }

    static FluidStack drainFullBucket(IFluidHandler container, FluidStack available) {
        if (available.getAmount() != FluidType.BUCKET_VOLUME) {
            return FluidStack.EMPTY;
        }
        FluidStack drained = container.drain(available.copy(), FluidAction.EXECUTE);
        return drained.getAmount() == FluidType.BUCKET_VOLUME && FluidStack.isSameFluidSameComponents(drained, available)
                ? drained : FluidStack.EMPTY;
    }

    private void withdrawFluid(FluidStack fluid) {
        NetworkNode server = terminalServer();
        ItemStack carried = getCarried();
        NetworkNode router = router();
        if (server == null || router == null || !world().transfers.canQueue(player.getUUID())
                || world().transfers.awaitingCursor(this)) {
            return;
        }
        var terminal = Transfers.Endpoint.player(player, router, node);
        var remote = Transfers.Endpoint.node(server);
        var path = world().transfers.route(remote, terminal, player.serverLevel());
        if (path.isEmpty()) {
            return;
        }
        if (carried.isEmpty()) {
            withdrawBucket(server, fluid, remote, terminal, path);
            return;
        }
        if (carried.getCount() != 1 && !carried.is(Items.BUCKET)) {
            return;
        }
        ItemStack original = carried.copyWithCount(1);
        var container = original.copy().getCapability(Capabilities.FluidHandler.ITEM);
        if (container == null) {
            return;
        }
        FluidStack requested = fluid.copyWithAmount(1000);
        FluidStack available = world().storage.drain(server, requested, FluidAction.SIMULATE);
        int amount = container.fill(available, FluidAction.SIMULATE);
        if (amount <= 0 || original.is(Items.BUCKET) && amount != 1000) {
            return;
        }
        var taken = world().storage.takeFluid(server, fluid.copyWithAmount(amount), FluidAction.EXECUTE);
        if (original.is(Items.BUCKET) && taken.stack().getAmount() != 1000) {
            restoreFluid(server, taken);
            return;
        }
        int inserted = container.fill(taken.stack().copy(), FluidAction.EXECUTE);
        taken.stack().shrink(inserted);
        restoreFluid(server, taken);
        if (inserted <= 0) {
            return;
        }
        world().transfers.fluidContainer(remote, terminal, player.getUUID(), new Withdrawal<>(fluid.copyWithAmount(inserted), taken.virtual()),
                container.getContainer(), new Withdrawal<>(original, false), false, this, path, player.serverLevel());
        if (carried.getCount() > 1) {
            ItemStack remainingBuckets = carried.copyWithCount(carried.getCount() - 1);
            world().transfers.recover(player.getUUID(), remainingBuckets);
            world().transfers.claim(player);
        }
        setCarried(ItemStack.EMPTY);
    }

    boolean receiveFluidOnCursor(ItemStack filledContainer) {
        if (!getCarried().isEmpty()) {
            return false;
        }
        clearRemoteCursor();
        setCarried(filledContainer);
        return true;
    }

    private void withdrawBucket(NetworkNode server, FluidStack fluid, Transfers.Endpoint remote, Transfers.Endpoint terminal,
                                List<NetworkNode> path) {
        ItemStack emptyBucket = Items.BUCKET.getDefaultInstance();
        FluidStack requested = fluid.copyWithAmount(1000);
        if (world().storage.drain(server, requested, FluidAction.SIMULATE).getAmount() != 1000) {
            return;
        }
        var bucket = emptyBucket.copy().getCapability(Capabilities.FluidHandler.ITEM);
        if (bucket == null || bucket.fill(requested, FluidAction.EXECUTE) != 1000) {
            return;
        }
        boolean serverBucket = !world().storage.extract(server, emptyBucket, 1, true).isEmpty();
        int playerSlot = -1;
        if (!serverBucket) {
            for (int slot = 0; slot < player.getInventory().items.size(); slot++) {
                if (ItemStack.isSameItemSameComponents(emptyBucket, player.getInventory().getItem(slot))) {
                    playerSlot = slot;
                    break;
                }
            }
            if (playerSlot < 0) {
                return;
            }
        }
        var removed = serverBucket ? world().storage.takeItems(server, emptyBucket, 1, false)
                : new Withdrawal<>(player.getInventory().removeItem(playerSlot, 1), false);
        if (removed.stack().isEmpty()) {
            return;
        }
        var taken = world().storage.takeFluid(server, requested, FluidAction.EXECUTE);
        if (taken.stack().getAmount() != 1000) {
            restoreFluid(server, taken);
            if (!removed.virtual()) {
                ItemStack returned = serverBucket ? world().storage.restoreItems(server, removed.stack()) : removed.stack();
                player.getInventory().add(returned);
                world().transfers.recover(player.getUUID(), returned);
            }
            return;
        }
        world().transfers.fluidContainer(remote, terminal, player.getUUID(), taken, bucket.getContainer(), removed,
                serverBucket, this, path, player.serverLevel());
    }

    private void restoreFluid(NetworkNode server, Withdrawal<FluidStack> taken) {
        FluidStack fluid = taken.stack();
        if (!taken.virtual() && !fluid.isEmpty()) {
            fluid.shrink(world().storage.restoreFluid(server, fluid));
            world().transfers.recoverFluid(player.getUUID(), fluid);
        }
    }

    private void refreshRecipe() {
        if (grid == null || player == null) {
            return;
        }
        if (ItemStack.listMatches(lastCraftInput, grid.getItems())) {
            return;
        }
        lastCraftInput = grid.getItems().stream().map(ItemStack::copy).toList();
        CraftingInput input = CraftingInput.of(3, 3, grid.getItems());
        recipePreview = PolymorphSupport.recipe(this, player, input).orElse(null);
        result.setItem(0, recipePreview == null ? ItemStack.EMPTY : recipePreview.value().assemble(input, player.registryAccess()));
    }

    @Override
    public void slotsChanged(Container container) {
        super.slotsChanged(container);
        lastCraftInput = List.of();
        refreshRecipe();
    }

    private UUID draftId() {
        return node == null ? portable : node.id();
    }

    private boolean draftBusy() {
        return grid != null && (player == null ? clientView.getBoolean("DraftPending")
                : world().transfers.draftPending(draftId(), player.getUUID()));
    }

    private enum Fill {FAILED, READY, PENDING}

    private Fill fillRecipe(CraftingRecipe recipe, boolean bulk, boolean network) {
        return fillRecipe(recipe, bulk ? -1 : 0, network, null);
    }

    private Fill fillRecipe(CraftingRecipe recipe, int limit, boolean network, CraftBatch batch) {
        if (grid == null || draftBusy()) {
            return Fill.FAILED;
        }
        NetworkNode server = network ? terminalServer() : null;
        List<StorageNetwork.Stock> available = world().storage.stock(server);
        List<CraftingPlanner.Placement> plan = CraftingPlanner.plan(recipe, grid, player, available);
        if (plan == null) {
            return Fill.FAILED;
        }
        if (limit != 0) {
            var ingredients = new ArrayList<>(grid.getItems());
            plan.forEach(change -> ingredients.set(change.index(), change.sample()));
            ItemStack output = recipe.assemble(CraftingInput.of(3, 3, ingredients), player.registryAccess());
            if (output.isEmpty()) {
                return Fill.FAILED;
            }
            int wanted = (limit < 0 ? output.getMaxStackSize() : Math.min(limit, CraftingPlanner.inventorySpace(player, output)))
                    / output.getCount();
            if (wanted <= 0) {
                return Fill.FAILED;
            }
            plan = CraftingPlanner.topUp(plan, grid, player, available, wanted);
        }
        List<CraftingPlanner.Placement> remote = plan.stream().filter(change -> change.playerSlot() < 0).toList();
        int remoteCount = remote.stream().mapToInt(change -> change.sample().getCount()).sum();
        boolean instant = remoteCount < INSTANT_ITEM_LIMIT && remote.stream().allMatch(change -> change.sample().isStackable());
        Transfers.Endpoint source = null;
        Transfers.Endpoint target = null;
        List<NetworkNode> path = List.of();
        if (!remote.isEmpty()) {
            NetworkNode router = router();
            if (server == null || router == null || !instant && world().transfers.queueSpace(player.getUUID()) < remote.size()) {
                return Fill.FAILED;
            }
            source = Transfers.Endpoint.node(server);
            target = Transfers.Endpoint.player(player, router, node);
            if (batch == null) {
                path = world().transfers.route(source, target, player.serverLevel());
            } else {
                if (!server.id().equals(batch.server) || !router.id().equals(batch.router)) {
                    return Fill.FAILED;
                }
                if (batch.path == null) {
                    batch.path = world().transfers.route(source, target, player.serverLevel());
                }
                path = batch.path;
            }
            if (path.isEmpty()) {
                return Fill.FAILED;
            }
        }
        List<Withdrawal<ItemStack>> held = new ArrayList<>();
        for (CraftingPlanner.Placement change : remote) {
            var extracted = world().storage.takeItems(server, change.sample(), change.sample().getCount(), false);
            held.add(extracted);
            if (extracted.stack().getCount() != change.sample().getCount()) {
                held.forEach(stack -> restoreItems(server, stack));
                return Fill.FAILED;
            }
        }
        for (CraftingPlanner.Placement change : plan) {
            if (change.playerSlot() < 0) {
                continue;
            }
            ItemStack moved = player.getInventory().removeItem(change.playerSlot(), change.sample().getCount());
            int present = grid.getItem(change.index()).getCount();
            grid.setItem(change.index(), moved.copyWithCount(present + moved.getCount()));
        }
        for (int i = 0; i < remote.size(); i++) {
            int slot = remote.get(i).index();
            var fetched = held.get(i);
            if (instant) {
                grid.setItem(slot, fetched.stack().copyWithCount(grid.getItem(slot).getCount() + fetched.stack().getCount()));
            } else {
                world().transfers.fillDraft(source, target, draftId(), slot, fetched, path, player.serverLevel());
            }
        }
        refreshRecipe();
        notice = instant ? "" : "logistics.jei.waiting";
        return instant ? Fill.READY : Fill.PENDING;
    }

    private void craft(int action) {
        if (grid == null || player == null || draftBusy() || craftBatch != null || action < 0 || action > 2) {
            return;
        }
        refreshRecipe();
        var initial = recipePreview;
        if (initial == null) {
            return;
        }
        if (action > 0) {
            var output = result.getItem(0).copy();
            var server = terminalServer();
            int groups = action == 2 ? server == null ? 36 : server.type().capacity : 1;
            int limit = Math.min(groups * output.getMaxStackSize(), CraftingPlanner.inventorySpace(player, output));
            if (!output.isEmpty() && limit >= output.getCount()) {
                craftBatch = new CraftBatch(initial, output, selectedServer, selectedRouter, limit);
                advanceCraft();
            }
            return;
        }
        clearRemoteCursor();
        setCarried(CraftingPlanner.finish(player, grid, initial.id(), false, getCarried()));
        refreshRecipe();
    }

    private void advanceCraft() {
        var batch = craftBatch;
        if (batch == null || draftBusy()) {
            return;
        }
        if (!batch.filled) {
            batch.filled = true;
            if (fillRecipe(batch.recipe.value(), batch.remaining, true, batch) == Fill.PENDING) {
                return;
            }
        }
        int crafted = CraftingPlanner.finishBatch(player, grid, batch.recipe.id(), batch.remaining);
        batch.remaining -= crafted;
        batch.filled = false;
        if (crafted == 0 || batch.remaining < batch.output.getCount()
                || CraftingPlanner.inventorySpace(player, batch.output) < batch.output.getCount()) {
            craftBatch = null;
            notice = "";
        }
        refreshRecipe();
    }

    @Override
    public void removed(Player viewer) {
        if (player != null && mode.hasPlayerInventory()) {
            world().transfers.closeCursor(this);
            if (craftBatch != null && craftBatch.filled && draftBusy()) {
                world().continueCraft(draftId(), player.getUUID(), craftBatch.recipe.id(), craftBatch.remaining);
            }
        }
        super.removed(viewer);
    }

    private boolean canNetworkDrag() {
        return grid != null && !getCarried().isEmpty() && ItemStack.isSameItemSameComponents(remoteCursor, getCarried());
    }

    private void clearRemoteCursor() {
        remoteCursor = ItemStack.EMPTY;
        remotePickupAction = -1;
    }

    @Override
    public void clicked(int slot, int button, ClickType type, Player viewer) {
        ItemStack before = getCarried().copy();
        super.clicked(slot, button, type, viewer);
        ItemStack carried = getCarried();
        if (carried.isEmpty() || !ItemStack.isSameItemSameComponents(remoteCursor, carried)
                || carried.getCount() > before.getCount()) {
            clearRemoteCursor();
        }
    }

    private void fillDraggedSlots(int mask) {
        if (!canNetworkDrag() || draftBusy()) {
            return;
        }
        ItemStack held = getCarried().copy();
        ItemStack sample = remoteCursor;
        NetworkNode server = terminalServer();
        NetworkNode router = router();
        var path = server == null || router == null ? List.<NetworkNode>of()
                : world().transfers.route(Transfers.Endpoint.node(server), Transfers.Endpoint.player(player, router, node), player.serverLevel());
        for (int i = 0; i < grid.getContainerSize(); i++) {
            ItemStack existing = grid.getItem(i);
            if ((mask & 1 << i) == 0 || !existing.isEmpty()
                    && (!ItemStack.isSameItemSameComponents(existing, sample) || existing.getCount() >= sample.getMaxStackSize())) {
                continue;
            }
            if (!held.isEmpty()) {
                grid.setItem(i, sample.copyWithCount(existing.getCount() + 1));
                held.shrink(1);
            } else if (server != null && !path.isEmpty()
                    && !world().storage.extract(server, sample, 1, true).isEmpty()
                    && Transfers.immediateItems(path, sample, 1)) {
                ItemStack fetched = world().storage.extract(server, sample, 1, false);
                if (!fetched.isEmpty()) {
                    grid.setItem(i, fetched.copyWithCount(existing.getCount() + fetched.getCount()));
                }
            }
        }
        setCarried(held);
        if (held.isEmpty()) {
            clearRemoteCursor();
        }
        refreshRecipe();
    }

    @Override
    public ItemStack quickMoveStack(Player viewer, int index) {
        if (mode == Mode.TICKER && index >= 0 && index < slots.size()) {
            if (tickerMap()) {
                return ItemStack.EMPTY;
            }
            Slot slot = slots.get(index);
            ItemStack original = slot.getItem().copy();
            ItemStack remaining = original.copy();
            if (remaining.isEmpty() || !(index < 36 ? moveItemStackTo(remaining, 36, slots.size(), false)
                    : moveItemStackTo(remaining, 0, 36, true))) {
                return ItemStack.EMPTY;
            }
            slot.setByPlayer(remaining);
            return original;
        }
        if (player == null || !mode.hasPlayerInventory() || index < 0 || index >= slots.size()) {
            return ItemStack.EMPTY;
        }
        Slot slot = slots.get(index);
        ItemStack stack = slot.getItem();
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack original = stack.copy();
        if (index < 36) {
            ItemStack remainder = deposit(stack);
            slot.set(remainder);
            if (remainder.getCount() == original.getCount()) {
                return ItemStack.EMPTY;
            }
        } else if (grid != null && !draftBusy() && index < 45 && moveItemStackTo(stack, 0, 36, false)) {
            slot.setChanged();
        } else {
            return ItemStack.EMPTY;
        }
        return original;
    }
}
