package dev.createnetworklogistics;

import com.simibubi.create.api.packager.InventoryIdentifier;
import com.simibubi.create.content.fluids.hosePulley.HosePulleyBlockEntity;
import com.simibubi.create.content.fluids.hosePulley.HosePulleyFluidHandler;
import com.simibubi.create.content.fluids.tank.CreativeFluidTankBlockEntity.CreativeSmartFluidTank;
import com.simibubi.create.content.fluids.tank.FluidTankBlockEntity;
import com.simibubi.create.content.fluids.transfer.FluidDrainingBehaviour;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.crate.BottomlessItemHandler;
import com.simibubi.create.content.logistics.packager.PackagerBlock;
import com.simibubi.create.content.logistics.vault.ItemVaultBlockEntity;
import com.simibubi.create.foundation.blockEntity.IMultiBlockEntityContainer;
import com.mojang.logging.LogUtils;
import dev.createnetworklogistics.api.InfiniteSupply;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntPredicate;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import net.createmod.catnip.math.BlockFace;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.BlockCapability;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;

final class StorageNetwork {
    private static final TagKey<Block> INFINITE_ITEMS = TagKey.create(Registries.BLOCK, NetworkContent.id("infinite_item_sources"));
    private static final TagKey<Block> INFINITE_FLUIDS = TagKey.create(Registries.BLOCK, NetworkContent.id("infinite_fluid_sources"));

    private record Face(BlockPos pos, Direction side, BlockPos connector) {}
    private record Inventory<T>(T handler, Face source, List<Face> paths) {}
    private record BusGroup(Map<BlockPos, PassiveNode> connectors, List<Face> endpoints, Set<NetworkNode> servers) {}
    private record Groups(long revision, long time, Map<BlockPos, BusGroup> byConnector) {}
    private record Scan(long revision, long time, List<Face> endpoints, Map<BlockPos, PassiveNode> connectors,
                        Set<BlockPos> starts, Set<BlockPos> unfiltered, Map<StackKey, Set<BlockPos>> itemPaths,
                        Map<PassiveNode, List<ListSlot>> listRules, Set<BlockPos> withoutLists,
                        Map<ListSlot, Set<BlockPos>> listPaths) {
        boolean allows(List<Face> paths, ItemStack stack) {
            if (paths.stream().anyMatch(face -> face.connector == null || unfiltered.contains(face.connector))) {
                return true;
            }
            if (stack.isEmpty()) {
                return false;
            }
            if (itemPaths.size() >= 64) {
                itemPaths.clear();
            }
            var reachable = itemPaths.computeIfAbsent(new StackKey(stack.copyWithCount(1)),
                    key -> reachable(connectors, starts, node -> node.allowsItem(key.stack)));
            return paths.stream().anyMatch(face -> reachable.contains(face.connector));
        }

        List<ListSlot> listedSlots(List<Face> paths) {
            if (paths.stream().anyMatch(face -> face.connector == null || withoutLists.contains(face.connector))) {
                return null;
            }
            List<ListSlot> result = new ArrayList<>();
            for (List<ListSlot> rule : listRules.values()) {
                for (ListSlot entry : rule) {
                    var reachable = listPaths.computeIfAbsent(entry, candidate -> reachable(connectors, starts, node -> {
                        var allowed = listRules.get(node);
                        return allowed == null || allowed.stream().anyMatch(other ->
                                other.matches(candidate.sample) && (candidate.exact || !other.exact));
                    }));
                    if (paths.stream().anyMatch(face -> reachable.contains(face.connector))) {
                        addListSlot(result, entry);
                    }
                }
            }
            return result;
        }
    }
    record ListSlot(ItemStack sample, boolean exact) {
        boolean matches(ItemStack item) {
            return exact ? ItemStack.isSameItemSameComponents(sample, item) : ItemStack.isSameItem(sample, item);
        }

        @Override public int hashCode() { return exact ? ItemStack.hashItemAndComponents(sample) : sample.getItem().hashCode(); }
        @Override public boolean equals(Object other) {
            return other instanceof ListSlot slot && exact == slot.exact && matches(slot.sample);
        }
    }

    private static void addListSlot(List<ListSlot> slots, ListSlot entry) {
        if (slots.stream().anyMatch(slot -> slot.matches(entry.sample) && (entry.exact || !slot.exact))) {
            return;
        }
        if (!entry.exact) {
            slots.removeIf(slot -> entry.matches(slot.sample));
        }
        slots.add(entry);
    }
    record Stock(ItemStack stack, long count, boolean infinite) {}
    record FluidStock(FluidStack stack, long count, boolean infinite, long priming) {}
    record Withdrawal<T>(T stack, boolean virtual) {}
    record ItemCapacity(long used, long limit, long emptySlots, long slots) {}
    record FluidCapacity(long used, long limit, long emptySlots, long slots) {}
    record Capacity(ItemCapacity items, FluidCapacity fluids) {}
    record StackKey(ItemStack stack) {
        @Override public int hashCode() { return ItemStack.hashItemAndComponents(stack); }
        @Override public boolean equals(Object other) {
            return other instanceof StackKey key && ItemStack.isSameItemSameComponents(stack, key.stack);
        }
    }
    record FluidKey(FluidStack stack) {
        @Override public int hashCode() { return FluidStack.hashFluidAndComponents(stack); }
        @Override public boolean equals(Object other) {
            return other instanceof FluidKey key && FluidStack.isSameFluidSameComponents(stack, key.stack);
        }
    }

    private record Quantity(long finite, boolean infinite, long priming) {
        static Quantity add(Quantity first, Quantity second) {
            return new Quantity(first.finite + second.finite, first.infinite || second.infinite, first.priming + second.priming);
        }

        long available(int limit) {
            if (!infinite) {
                return finite;
            }
            return limit == 0 ? Long.MAX_VALUE : limit;
        }
    }

    private final NetworkWorld world;
    private final Map<UUID, Scan> cache = new HashMap<>();
    private final Map<ServerLevel, Groups> groupsByLevel = new IdentityHashMap<>();
    private boolean organizing;

    StorageNetwork(NetworkWorld world) {
        this.world = world;
    }

    boolean organizing() { return organizing; }

    void forget(UUID id) {
        cache.remove(id);
    }

    private static PassiveNode connector(ServerLevel level, BlockPos pos) {
        if (level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof PassiveNode node
                && StorageConnections.connector(node.getBlockState())) {
            return node;
        }
        return null;
    }

    BlockState interfaceLights(ServerLevel level, BlockPos pos, BlockState state) {
        BusGroup group = group(level, pos);
        return state.setValue(AccessInterfaceBlock.SERVER_CONNECTED, group != null && !group.servers.isEmpty())
                .setValue(AccessInterfaceBlock.CONTAINER_CONNECTED, group != null && !group.endpoints.isEmpty());
    }

    private static NetworkNode adjacentServer(ServerLevel level, BlockPos pos, Direction side) {
        BlockPos target = pos.relative(side);
        return level.hasChunkAt(target) && level.getBlockEntity(target) instanceof PoweredNode server
                && StorageConnections.serverFace(server.getBlockState(), side.getOpposite()) ? server : null;
    }

    private Scan scan(NetworkNode server) {
        ServerLevel level = server.level();
        long time = level.getGameTime();
        Scan cached = cache.get(server.id());
        if (cached != null && cached.revision == world.storageRevision() && time - cached.time < 40) {
            return cached;
        }
        var starts = new LinkedHashSet<BlockPos>();
        var groups = java.util.Collections.newSetFromMap(new IdentityHashMap<BusGroup, Boolean>());
        Map<BlockPos, PassiveNode> connectors = new LinkedHashMap<>();
        List<Face> faces = new ArrayList<>();
        for (Direction direction : Direction.values()) {
            if (!StorageConnections.serverFace(server.entity().getBlockState(), direction)) {
                continue;
            }
            BlockPos adjacent = server.pos().relative(direction);
            BusGroup group = group(level, adjacent);
            if (group == null) {
                if (level.hasChunkAt(adjacent) && level.getBlockEntity(adjacent) instanceof StorageDrive) {
                    faces.add(new Face(adjacent, direction.getOpposite(), null));
                }
                continue;
            }
            starts.add(adjacent);
            if (groups.add(group)) {
                connectors.putAll(group.connectors);
                faces.addAll(group.endpoints);
            }
        }
        faces.sort(Comparator.comparingLong((Face face) -> face.pos.asLong()).thenComparingInt(face -> face.side.ordinal()));
        Set<BlockPos> unfiltered = reachable(connectors, starts, node -> !node.hasItemFilter());
        Map<PassiveNode, List<ListSlot>> listRules = new HashMap<>();
        for (PassiveNode connector : connectors.values()) {
            var list = connector.listFilter();
            if (list != null) {
                List<ListSlot> entries = new ArrayList<>();
                for (var entry : list.containedItems) {
                    if (!entry.isFilterItem() && !entry.item().isEmpty()) {
                        addListSlot(entries, new ListSlot(entry.item().copyWithCount(1), list.shouldRespectNBT));
                    }
                }
                listRules.put(connector, entries);
            }
        }
        Set<BlockPos> withoutLists = listRules.isEmpty() ? connectors.keySet()
                : reachable(connectors, starts, node -> !listRules.containsKey(node));
        Scan scan = new Scan(world.storageRevision(), time, faces, connectors, starts, unfiltered, new HashMap<>(),
                listRules, withoutLists, new HashMap<>());
        cache.put(server.id(), scan);
        return scan;
    }

    private BusGroup group(ServerLevel level, BlockPos start) {
        if (connector(level, start) == null) {
            return null;
        }
        long time = level.getGameTime();
        Groups cached = groupsByLevel.get(level);
        if (cached == null || cached.revision != world.storageRevision() || time - cached.time >= 40) {
            cached = new Groups(world.storageRevision(), time, new HashMap<>());
            groupsByLevel.put(level, cached);
        }
        BusGroup group = cached.byConnector.get(start);
        if (group == null) {
            group = discoverGroup(level, start);
            for (BlockPos pos : group.connectors.keySet()) {
                cached.byConnector.put(pos, group);
            }
        }
        return group;
    }

    private static BusGroup discoverGroup(ServerLevel level, BlockPos start) {
        var frontier = new ArrayDeque<BlockPos>();
        frontier.add(start);
        var visited = new HashSet<BlockPos>();
        Map<BlockPos, PassiveNode> connectors = new LinkedHashMap<>();
        List<Face> endpoints = new ArrayList<>();
        Set<NetworkNode> servers = new LinkedHashSet<>();
        while (!frontier.isEmpty()) {
            BlockPos pos = frontier.removeFirst();
            if (!visited.add(pos)) {
                continue;
            }
            PassiveNode node = connector(level, pos);
            if (node == null) {
                continue;
            }
            connectors.put(pos, node);
            for (Direction side : Direction.values()) {
                BlockPos adjacent = pos.relative(side);
                frontier.addLast(adjacent);
                NetworkNode server = adjacentServer(level, pos, side);
                if (server != null) {
                    servers.add(server);
                } else if (level.hasChunkAt(adjacent) && (node.type().family == DeviceType.Family.BUS
                        ? !StorageConnections.rejectsBus(level.getBlockState(adjacent)) : side == node.facing())
                        && StorageConnections.hasInventory(level, adjacent, side.getOpposite())) {
                    endpoints.add(new Face(adjacent, side.getOpposite(), pos));
                }
            }
        }
        // Each server-backed packager belongs to the network's output, outside its source inventory.
        endpoints.removeIf(face -> {
            BlockState state = level.getBlockState(face.pos);
            if (!(state.getBlock() instanceof PackagerBlock)) {
                return false;
            }
            NetworkNode backing = adjacentServer(level, face.pos, state.getValue(PackagerBlock.FACING).getOpposite());
            return servers.contains(backing);
        });
        return new BusGroup(connectors, endpoints, servers);
    }

    static <T> Set<BlockPos> reachable(Map<BlockPos, T> connectors, Set<BlockPos> starts, Predicate<T> passes) {
        var frontier = new ArrayDeque<>(starts);
        var visited = new HashSet<BlockPos>();
        var result = new HashSet<BlockPos>();
        while (!frontier.isEmpty()) {
            BlockPos pos = frontier.removeFirst();
            T node = connectors.get(pos);
            if (node == null || !visited.add(pos) || !passes.test(node)) {
                continue;
            }
            result.add(pos);
            for (Direction side : Direction.values()) {
                frontier.addLast(pos.relative(side));
            }
        }
        return result;
    }

    List<Items> itemHandlers(NetworkNode server) {
        return itemHandlers(server, false);
    }

    private List<Items> itemHandlers(NetworkNode server, boolean measureSlots) {
        return organizing ? List.of() : scanItemHandlers(server, measureSlots);
    }

    private List<Items> scanItemHandlers(NetworkNode server, boolean measureSlots) {
        if (server == null || server instanceof NetworkRecord || !server.online() || !server.type().items) {
            return List.of();
        }
        ServerLevel level = server.level();
        Scan scan = scan(server);
        return inventories(server, scan, Capabilities.ItemHandler.BLOCK).stream().map(inventory -> new Items(
                inventory.handler, stack -> scan.allows(inventory.paths, stack),
                inventory.handler instanceof BottomlessItemHandler || level.getBlockState(inventory.source.pos).is(INFINITE_ITEMS),
                level.getCapability(InfiniteSupply.BLOCK, inventory.source.pos, inventory.source.side),
                measureSlots ? scan.listedSlots(inventory.paths) : null, level.getBlockEntity(inventory.source.pos))).toList();
    }

    private <T> List<Inventory<T>> inventories(NetworkNode server, Scan scan, BlockCapability<T, Direction> capability) {
        ServerLevel level = server.level();
        Map<BlockPos, Inventory<T>> positions = new HashMap<>();
        Map<InventoryIdentifier, Inventory<T>> identities = new HashMap<>();
        Map<T, Inventory<T>> handlers = new IdentityHashMap<>();
        List<Inventory<T>> result = new ArrayList<>();
        for (Face face : scan.endpoints) {
            if (!level.hasChunkAt(face.pos)) {
                continue;
            }
            BlockState state = level.getBlockState(face.pos);
            boolean fromBus = face.connector != null && scan.connectors.get(face.connector).type().family == DeviceType.Family.BUS;
            if (!StorageConnections.canExposeStorage(state) || fromBus && StorageConnections.rejectsBus(state)
                    || state.getBlock() instanceof PackagerBlock
                    && face.pos.relative(state.getValue(PackagerBlock.FACING).getOpposite()).equals(server.pos())) {
                continue;
            }
            var entity = level.getBlockEntity(face.pos);
            T handler = entity instanceof StorageDrive drive
                    ? capability.typeClass().cast(capability == Capabilities.ItemHandler.BLOCK ? drive.items() : drive.fluids())
                    : level.getCapability(capability, face.pos, face.side);
            if (handler == null) {
                continue;
            }
            InventoryIdentifier id;
            if (capability == Capabilities.ItemHandler.BLOCK && entity instanceof ItemVaultBlockEntity vault) {
                BlockPos controller = vault.getController();
                if (!level.hasChunkAt(controller) || !(level.getBlockEntity(controller) instanceof ItemVaultBlockEntity root)
                        || !root.isController() || vault.getType() != root.getType()) {
                    continue;
                }
                // Every segment exposes the whole vault. Read the controller's current inventory once.
                handler = level.getCapability(capability, controller, face.side);
                if (handler == null) {
                    continue;
                }
                id = new InventoryIdentifier.Single(controller);
            } else if (capability == Capabilities.FluidHandler.BLOCK
                    && entity instanceof IMultiBlockEntityContainer.Fluid multi) {
                BlockPos controller = multi.getController();
                if (!level.hasChunkAt(controller) || !(level.getBlockEntity(controller) instanceof IMultiBlockEntityContainer.Fluid root)
                        || !root.isController() || !level.getBlockState(controller).is(state.getBlock())) {
                    continue;
                }
                if (root instanceof FluidTankBlockEntity) {
                    // A tank segment can still hold an older capability reference after its controller changes.
                    handler = level.getCapability(capability, controller, face.side);
                    if (handler == null) {
                        continue;
                    }
                }
                id = new InventoryIdentifier.Single(controller);
            } else {
                id = inventoryIdentity(level, face);
            }
            Inventory<T> inventory = positions.get(face.pos);
            if (inventory == null && id != null) {
                inventory = identities.get(id);
            }
            if (inventory == null) {
                inventory = handlers.get(handler);
            }
            if (inventory == null) {
                inventory = new Inventory<>(handler, face, new ArrayList<>());
                result.add(inventory);
            }
            positions.putIfAbsent(face.pos, inventory);
            if (id != null) {
                identities.putIfAbsent(id, inventory);
            }
            handlers.putIfAbsent(handler, inventory);
            inventory.paths.add(face);
        }
        return result;
    }

    private static InventoryIdentifier inventoryIdentity(ServerLevel level, Face face) {
        if (level.getBlockEntity(face.pos) instanceof ItemVaultBlockEntity vault) {
            return new InventoryIdentifier.Single(vault.getController());
        }
        return InventoryIdentifier.get(level, new BlockFace(face.pos, face.side));
    }

    record Items(IItemHandler inventory, Predicate<ItemStack> filter, boolean bottomless, InfiniteSupply supply,
                 List<ListSlot> listedSlots, BlockEntity entity) implements IItemHandler {
        Items(IItemHandler inventory, Predicate<ItemStack> filter, boolean bottomless, InfiniteSupply supply) {
            this(inventory, filter, bottomless, supply, null, null);
        }

        boolean infinite(int slot) {
            return bottomless || supply != null && supply.itemSlot(slot) || saturated(slot);
        }

        private boolean saturated(int slot) { return inventory.getStackInSlot(slot).getCount() >= StorageDrive.ITEM_LIMIT; }

        @Override public int getSlots() { return inventory.getSlots(); }
        @Override public int getSlotLimit(int slot) { return inventory.getSlotLimit(slot); }

        @Override
        public ItemStack getStackInSlot(int slot) {
            ItemStack stack = inventory.getStackInSlot(slot);
            return filter.test(stack) ? stack : ItemStack.EMPTY;
        }

        @Override
        public boolean isItemValid(int slot, ItemStack stack) {
            return mayInsert(slot, stack) && (infinite(slot) || inventory.isItemValid(slot, stack));
        }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (!mayInsert(slot, stack)) {
                return stack;
            }
            return infinite(slot) ? ItemStack.EMPTY : inventory.insertItem(slot, stack, simulate);
        }

        private boolean mayInsert(int slot, ItemStack stack) {
            return !stack.isEmpty() && filter.test(stack) && (!infinite(slot)
                    || ItemStack.isSameItemSameComponents(inventory.getStackInSlot(slot), stack));
        }

        @Override
        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            var sample = inventory.getStackInSlot(slot);
            if (sample.isEmpty() || !filter.test(sample) || amount <= 0) {
                return ItemStack.EMPTY;
            }
            return infinite(slot) ? sample.copyWithCount(amount) : inventory.extractItem(slot, amount, simulate);
        }
    }

    record ItemSlot(Items handler, int index, ItemStack stack, int capacity, boolean infinite) {
        int priority() {
            if (handler.entity instanceof StorageDrive) {
                return 0;
            }
            return infinite && stack.getCount() < StorageDrive.ITEM_LIMIT ? 2 : 1;
        }
    }

    static List<ItemSlot> orderedItemSlots(List<Items> handlers) {
        List<ItemSlot> slots = new ArrayList<>();
        for (Items handler : handlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                slots.add(new ItemSlot(handler, slot, handler.getStackInSlot(slot).copy(), handler.getSlotLimit(slot), handler.infinite(slot)));
            }
        }
        slots.sort(Comparator.comparingInt(ItemSlot::priority)
                .thenComparing(Comparator.comparingInt((ItemSlot slot) -> slot.stack.getCount()).reversed())
                .thenComparing(Comparator.comparingInt(ItemSlot::capacity).reversed()));
        return slots;
    }

    List<Stock> stock(NetworkNode server) {
        Map<StackKey, Quantity> counts = new LinkedHashMap<>();
        for (Items handler : itemHandlers(server)) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (!stack.isEmpty()) {
                    boolean infinite = handler.infinite(slot);
                    counts.merge(new StackKey(stack.copyWithCount(1)),
                            new Quantity(infinite ? 0 : stack.getCount(), infinite, 0), Quantity::add);
                }
            }
        }
        int limit = server == null ? 0 : server.settings().infiniteItemLimit;
        return counts.entrySet().stream().map(entry -> new Stock(entry.getKey().stack,
                entry.getValue().available(limit), entry.getValue().infinite)).toList();
    }

    ItemStack extract(NetworkNode server, ItemStack match, int amount, boolean simulate) {
        return takeItems(server, match, amount, simulate).stack;
    }

    Withdrawal<ItemStack> takeItems(NetworkNode server, ItemStack match, int amount, boolean simulate) {
        if (server == null || match.isEmpty() || amount <= 0) {
            return new Withdrawal<>(ItemStack.EMPTY, false);
        }
        List<Items> handlers = itemHandlers(server);
        if (hasInfiniteItem(handlers, match)) {
            int count = Math.min(amount, extractionLimit(server.settings().infiniteItemLimit));
            return new Withdrawal<>(match.copyWithCount(count), true);
        }
        int taken = 0;
        for (ItemSlot slot : orderedItemSlots(handlers)) {
            if (taken >= amount) {
                break;
            }
            if (!slot.infinite && ItemStack.isSameItemSameComponents(match, slot.stack)) {
                taken += slot.handler.extractItem(slot.index, amount - taken, simulate).getCount();
            }
        }
        return new Withdrawal<>(match.copyWithCount(taken), false);
    }

    static boolean hasInfiniteItem(List<Items> handlers, ItemStack sample) {
        if (sample.isEmpty()) {
            return false;
        }
        for (Items handler : handlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                if (ItemStack.isSameItemSameComponents(sample, handler.getStackInSlot(slot)) && handler.infinite(slot)) {
                    return true;
                }
            }
        }
        return false;
    }

    ItemStack insert(NetworkNode server, ItemStack stack, boolean simulate) {
        return insertIncoming(itemHandlers(server), stack, simulate);
    }

    static ItemStack insertIncoming(List<Items> handlers, ItemStack stack, boolean simulate) {
        if (stack.isEmpty() || hasInfiniteItem(handlers, stack)) {
            return ItemStack.EMPTY;
        }
        return insertFinite(handlers, stack, simulate);
    }

    int incomingSpace(NetworkNode server, ItemStack stack, long queued) {
        List<Items> handlers = itemHandlers(server);
        int offered = (int) Math.min(Integer.MAX_VALUE, stack.getCount() + queued);
        int available = offered - insertIncoming(handlers, stack.copyWithCount(offered), true).getCount();
        return (int) Math.max(0, available - queued);
    }

    ItemStack restoreItems(NetworkNode server, ItemStack stack) {
        List<Items> handlers = itemHandlers(server);
        return stack.isEmpty() || hasInfiniteItem(handlers, stack) ? stack : insertFinite(handlers, stack, false);
    }

    static ItemStack insertFinite(List<Items> handlers, ItemStack stack, boolean simulate) {
        List<ItemSlot> slots = orderedItemSlots(handlers);
        return insertNetworkSlots(slots, insertNetworkSlots(slots, stack, simulate, true), simulate, false);
    }

    private static ItemStack insertNetworkSlots(List<ItemSlot> slots, ItemStack stack, boolean simulate,
                                                boolean drives) {
        ItemStack remaining = stack;
        for (ItemSlot slot : slots) {
            if (remaining.isEmpty()) {
                break;
            }
            if ((slot.priority() == 0) == drives && !slot.handler.infinite(slot.index)
                    && (slot.stack.isEmpty() || ItemStack.isSameItemSameComponents(slot.stack, remaining))) {
                remaining = slot.handler.insertItem(slot.index, remaining, simulate);
            }
        }
        return remaining;
    }

    boolean unpack(NetworkNode server, List<ItemStack> contents, boolean simulate) {
        List<Items> handlers = itemHandlers(server);
        List<ItemSlot> slots = orderedItemSlots(handlers);
        Map<ItemSlot, ItemStack> reserved = new LinkedHashMap<>();
        for (ItemStack stack : contents) {
            if (hasInfiniteItem(handlers, stack)) {
                continue;
            }
            ItemStack remaining = reservePackageSlots(slots, reserved, stack, true);
            if (!reservePackageSlots(slots, reserved, remaining, false).isEmpty()) {
                return false;
            }
        }
        if (!simulate) {
            reserved.forEach((slot, stack) -> {
                int inserted = observedInsertion(slot, stack);
                world.transfers.recover(server.settings().owner, stack.copyWithCount(stack.getCount() - inserted));
            });
        }
        return true;
    }

    private static ItemStack reservePackageSlots(List<ItemSlot> slots, Map<ItemSlot, ItemStack> reserved,
                                                 ItemStack stack, boolean drives) {
        ItemStack remaining = stack;
        for (ItemSlot slot : slots) {
            if (remaining.isEmpty()) {
                break;
            }
            if (slot.infinite || (slot.priority() == 0) != drives
                    || !slot.stack.isEmpty() && !ItemStack.isSameItemSameComponents(slot.stack, remaining)) {
                continue;
            }
            ItemStack previous = reserved.getOrDefault(slot, ItemStack.EMPTY);
            if (!previous.isEmpty() && !ItemStack.isSameItemSameComponents(previous, remaining)) {
                continue;
            }
            int offered = remaining.getCount() + previous.getCount();
            int accepted = offered - slot.handler.insertItem(slot.index, remaining.copyWithCount(offered), true).getCount();
            if (accepted > previous.getCount()) {
                reserved.put(slot, remaining.copyWithCount(accepted));
                remaining = remaining.copyWithCount(offered - accepted);
            }
        }
        return remaining;
    }

    private static int observedInsertion(ItemSlot slot, ItemStack stack) {
        int offered = stack.getCount();
        try {
            return Math.clamp(offered - slot.handler.insertItem(slot.index, stack.copy(), false).getCount(), 0, offered);
        } catch (RuntimeException | LinkageError error) {
            LogUtils.getLogger().warn("Storage handler failed while unpacking into the network", error);
            ItemStack after = slot.handler.getStackInSlot(slot.index);
            return ItemStack.isSameItemSameComponents(stack, after)
                    ? Math.clamp(after.getCount() - slot.stack.getCount(), 0, offered) : 0;
        }
    }

    static ItemStack insert(IItemHandler handler, ItemStack stack, boolean simulate) {
        return insert(handler, stack, simulate, slot -> true);
    }

    private static ItemStack insert(IItemHandler handler, ItemStack stack, boolean simulate, IntPredicate allowedSlot) {
        ItemStack remaining = stack;
        for (int pass = 0; pass < 2; pass++) {
            for (int slot = 0; slot < handler.getSlots() && !remaining.isEmpty(); slot++) {
                if (!allowedSlot.test(slot)) {
                    continue;
                }
                ItemStack present = handler.getStackInSlot(slot);
                if (pass == 0 ? ItemStack.isSameItemSameComponents(present, remaining) : present.isEmpty()) {
                    remaining = handler.insertItem(slot, remaining, simulate);
                }
            }
        }
        return remaining;
    }

    static int extractionLimit(int limit) {
        return limit == 0 ? Integer.MAX_VALUE : limit;
    }

    static int createStockCount(long count, boolean infinite) {
        return infinite && count == Long.MAX_VALUE ? BigItemStack.INF : (int) Math.min(count, BigItemStack.INF - 1L);
    }

    record FluidSource(IFluidHandler handler, boolean bottomless, InfiniteSupply supply,
                       HosePulleyBlockEntity pulley, BlockEntity entity) {
        boolean fillsUntilInfinite() {
            return entity != null && FluidLogisticsSupport.isInfiniteTank(entity.getBlockState());
        }

        FluidStack contents(int tank) {
            FluidStack stack = handler.getFluidInTank(tank);
            // An empty pulley needs a drain attempt to start Create's liquid search.
            return stack.isEmpty() && pulley != null ? handler.drain(1000, IFluidHandler.FluidAction.SIMULATE) : stack;
        }

        boolean infinite(int tank, FluidStack stack) {
            if (fillsUntilInfinite()) {
                // This tank becomes readable only when the addon enables its infinite supply.
                return !stack.isEmpty() && (FluidLogisticsSupport.isInfinite(handler, stack)
                        || FluidStack.isSameFluidSameComponents(stack,
                                handler.drain(stack.copyWithAmount(1), IFluidHandler.FluidAction.SIMULATE)));
            }
            if (saturated(stack) || bottomless || supply != null && supply.fluidTank(tank)
                    || FluidLogisticsSupport.isInfinite(handler, stack)) {
                return true;
            }
            if (pulley == null || stack.isEmpty()) {
                return false;
            }
            var drainer = pulley.getBehaviour(FluidDrainingBehaviour.TYPE);
            var root = pulley.getBlockPos().below((int) Math.ceil(pulley.getInterpolatedOffset(1)));
            return drainer.isInfinite() && FluidStack.isSameFluidSameComponents(stack, drainer.getDrainableFluid(root))
                    && drainer.isInfinite();
        }

        boolean canFill(FluidStack fluid) {
            if (fillsUntilInfinite()) {
                // The addon's full tank accepts but voids further input. Only use it to supply fluid at that point.
                return handler.getTanks() > 0 && !infinite(0, handler.getFluidInTank(0));
            }
            for (int tank = 0; tank < handler.getTanks(); tank++) {
                FluidStack sample = contents(tank);
                if (!FluidStack.isSameFluidSameComponents(sample, fluid) && !saturated(sample) && infinite(tank, sample)) {
                    return false;
                }
            }
            return true;
        }

        boolean suppliesInfinitely(FluidStack fluid) {
            for (int tank = 0; tank < handler.getTanks(); tank++) {
                FluidStack sample = contents(tank);
                if (FluidStack.isSameFluidSameComponents(sample, fluid) && infinite(tank, sample)) {
                    return true;
                }
            }
            return false;
        }

        private boolean saturated(FluidStack stack) {
            return !fillsUntilInfinite() && stack.getAmount() >= StorageDrive.FLUID_LIMIT;
        }

    }

    private record FluidSlot(FluidSource source, FluidStack stack, int capacity, boolean infinite) {
        int priority() {
            if (source.entity instanceof StorageDrive) {
                return 0;
            }
            return infinite && !source.saturated(stack) ? 2 : 1;
        }
    }

    private static List<FluidSlot> orderedFluidSlots(List<FluidSource> sources, FluidStack match, boolean inserting) {
        List<FluidSlot> slots = new ArrayList<>();
        for (FluidSource source : sources) {
            for (int tank = 0; tank < source.handler.getTanks(); tank++) {
                FluidStack sample = source.contents(tank);
                if (FluidStack.isSameFluidSameComponents(sample, match)
                        || match.isEmpty() && !sample.isEmpty()
                        || inserting && sample.isEmpty() && source.handler.isFluidValid(tank, match)) {
                    boolean infinite = source.infinite(tank, sample);
                    if (inserting || !source.fillsUntilInfinite() || infinite) {
                        slots.add(new FluidSlot(source, sample, source.handler.getTankCapacity(tank), infinite));
                    }
                }
            }
        }
        slots.sort(Comparator.comparingInt(FluidSlot::priority)
                .thenComparing(Comparator.comparingInt((FluidSlot slot) -> slot.stack.getAmount()).reversed())
                .thenComparing(Comparator.comparingInt(FluidSlot::capacity).reversed()));
        return slots;
    }

    private static List<FluidSource> orderedFluidSources(List<FluidSource> sources, FluidStack match, boolean inserting) {
        var ordered = new LinkedHashSet<FluidSource>();
        orderedFluidSlots(sources, match, inserting).forEach(slot -> ordered.add(slot.source));
        // A handler may accept bulk fills without exposing an individually valid empty tank.
        if (inserting) {
            ordered.addAll(sources);
        }
        return List.copyOf(ordered);
    }

    private List<FluidSource> fluidSources(NetworkNode server) {
        return organizing ? List.of() : scanFluidSources(server);
    }

    private List<FluidSource> scanFluidSources(NetworkNode server) {
        if (server == null || server instanceof NetworkRecord || !server.online() || !server.type().fluids) {
            return List.of();
        }
        ServerLevel level = server.level();
        return inventories(server, scan(server), Capabilities.FluidHandler.BLOCK).stream().map(inventory -> {
            Face source = inventory.source;
            var pulley = inventory.handler instanceof HosePulleyFluidHandler
                    && level.getBlockEntity(source.pos) instanceof HosePulleyBlockEntity hose ? hose : null;
            BlockEntity entity = level.getBlockEntity(source.pos);
            if (entity instanceof IMultiBlockEntityContainer.Fluid multi) {
                entity = level.getBlockEntity(multi.getController());
            }
            return new FluidSource(inventory.handler,
                    inventory.handler instanceof CreativeSmartFluidTank || level.getBlockState(source.pos).is(INFINITE_FLUIDS),
                    level.getCapability(InfiniteSupply.BLOCK, source.pos, source.side), pulley, entity);
        }).toList();
    }

    List<FluidStock> fluids(NetworkNode server) {
        Map<FluidKey, Quantity> counts = new LinkedHashMap<>();
        for (FluidSource source : fluidSources(server)) {
            for (int tank = 0; tank < source.handler.getTanks(); tank++) {
                FluidStack stack = source.contents(tank);
                if (!stack.isEmpty()) {
                    boolean infinite = source.infinite(tank, stack);
                    boolean priming = !infinite && source.fillsUntilInfinite();
                    counts.merge(new FluidKey(stack.copyWithAmount(1)),
                            new Quantity(infinite || priming ? 0 : stack.getAmount(), infinite, priming ? stack.getAmount() : 0),
                            Quantity::add);
                }
            }
        }
        int limit = server == null ? 0 : server.settings().infiniteFluidLimit;
        return counts.entrySet().stream().map(entry -> new FluidStock(entry.getKey().stack,
                entry.getValue().available(limit), entry.getValue().infinite, entry.getValue().priming)).toList();
    }

    int fill(NetworkNode server, FluidStack fluid, IFluidHandler.FluidAction action) {
        if (fluid.isEmpty()) {
            return 0;
        }
        List<FluidSource> sources = fluidSources(server);
        return hasInfiniteFluid(sources, fluid) ? fluid.getAmount() : fillFinite(sources, fluid, action, false);
    }

    int restoreFluid(NetworkNode server, FluidStack fluid) {
        if (fluid.isEmpty()) {
            return 0;
        }
        List<FluidSource> sources = fluidSources(server);
        return hasInfiniteFluid(sources, fluid) ? 0 : fillFinite(sources, fluid, IFluidHandler.FluidAction.EXECUTE, true);
    }

    private static int fillFinite(List<FluidSource> sources, FluidStack fluid, IFluidHandler.FluidAction action, boolean returning) {
        int filled = 0;
        for (FluidSource source : orderedFluidSources(sources, fluid, true)) {
            if (returning && source.fillsUntilInfinite() || !source.canFill(fluid)) {
                continue;
            }
            filled += source.handler.fill(fluid.copyWithAmount(fluid.getAmount() - filled), action);
            if (filled >= fluid.getAmount()) {
                break;
            }
        }
        return filled;
    }

    FluidStack drain(NetworkNode server, FluidStack fluid, IFluidHandler.FluidAction action) {
        return takeFluid(server, fluid, action).stack;
    }

    Withdrawal<FluidStack> takeFluid(NetworkNode server, FluidStack fluid, IFluidHandler.FluidAction action) {
        if (server == null || fluid.isEmpty()) {
            return new Withdrawal<>(FluidStack.EMPTY, false);
        }
        return takeFluid(server, fluid, action, fluidSources(server));
    }

    FluidStack drain(NetworkNode server, int amount, IFluidHandler.FluidAction action) {
        if (server == null || amount <= 0) {
            return FluidStack.EMPTY;
        }
        List<FluidSource> sources = fluidSources(server);
        var tried = new HashSet<FluidKey>();
        for (FluidSlot slot : orderedFluidSlots(sources, FluidStack.EMPTY, false)) {
            if (tried.add(new FluidKey(slot.stack))) {
                FluidStack drained = takeFluid(server, slot.stack.copyWithAmount(amount), action, sources).stack;
                if (!drained.isEmpty()) {
                    return drained;
                }
            }
        }
        return FluidStack.EMPTY;
    }

    private static boolean hasInfiniteFluid(List<FluidSource> sources, FluidStack fluid) {
        return sources.stream().anyMatch(source -> source.suppliesInfinitely(fluid));
    }

    private static Withdrawal<FluidStack> takeFluid(NetworkNode server, FluidStack fluid, IFluidHandler.FluidAction action,
                                                     List<FluidSource> sources) {
        if (hasInfiniteFluid(sources, fluid)) {
            int amount = Math.min(fluid.getAmount(), extractionLimit(server.settings().infiniteFluidLimit));
            return new Withdrawal<>(fluid.copyWithAmount(amount), true);
        }
        int taken = 0;
        for (FluidSource source : orderedFluidSources(sources, fluid, false)) {
            int requested = fluid.getAmount() - taken;
            FluidStack part = source.handler.drain(fluid.copyWithAmount(requested), action);
            if (FluidStack.isSameFluidSameComponents(part, fluid)) {
                taken += Math.min(requested, part.getAmount());
            }
            if (taken >= fluid.getAmount()) {
                break;
            }
        }
        return new Withdrawal<>(fluid.copyWithAmount(taken), false);
    }

    boolean updateDrive(StorageDrive drive) {
        var level = (ServerLevel) drive.getLevel();
        BlockPos pos = drive.getBlockPos();
        Set<NetworkNode> attached = new LinkedHashSet<>();
        for (Direction side : Direction.values()) {
            NetworkNode direct = adjacentServer(level, pos, side);
            if (direct != null) {
                attached.add(direct);
            }
            BusGroup group = group(level, pos.relative(side));
            if (group != null && group.endpoints.stream().anyMatch(face -> face.pos.equals(pos))) {
                attached.addAll(group.servers);
            }
        }
        if (drive.room() > 0 && !organizing && attached.stream().anyMatch(NetworkNode::online)) {
            organizing = true;
            world.invalidateStorage();
            try {
                for (NetworkNode server : attached) {
                    if (drive.room() == 0) {
                        break;
                    }
                    if (server.online()) {
                        consolidateIntoDrive(server, drive);
                    }
                }
            } finally {
                organizing = false;
                world.invalidateStorage();
            }
        }
        return !attached.isEmpty();
    }

    private void consolidateIntoDrive(NetworkNode server, StorageDrive drive) {
        ItemStack item = drive.item();
        if (server.type().items && !item.isEmpty()) {
            List<Items> handlers = scanItemHandlers(server, false);
            if (hasInfiniteItem(handlers, item)
                    || handlers.stream().noneMatch(handler -> handler.entity == drive && handler.isItemValid(0, item))) {
                return;
            }
            int budget = server.type().capacity * 20 * item.getMaxStackSize();
            for (ItemSlot slot : orderedItemSlots(handlers)) {
                if (budget <= 0 || drive.room() <= 0) {
                    break;
                }
                Items handler = slot.handler;
                if (handler.entity instanceof StorageDrive || slot.infinite || !ItemStack.isSameItemSameComponents(item, slot.stack)) {
                    continue;
                }
                int amount = Math.min(drive.room(), budget);
                int index = slot.index;
                int moved = observedExtraction(amount, () -> {
                    ItemStack present = handler.inventory().getStackInSlot(index);
                    return ItemStack.isSameItemSameComponents(present, item) ? present.getCount() : 0;
                }, () -> {
                    ItemStack extracted = handler.extractItem(index, amount, false);
                    if (ItemStack.isSameItemSameComponents(item, extracted)) {
                        return extracted.getCount();
                    }
                    if (!extracted.isEmpty()) {
                        world.transfers.recover(server.settings().owner, handler.insertItem(index, extracted, false));
                    }
                    return 0;
                });
                drive.store(moved);
                budget -= moved;
            }
        }
        FluidStack fluid = drive.fluid();
        if (server.type().fluids && !fluid.isEmpty()) {
            List<FluidSource> sources = scanFluidSources(server);
            if (hasInfiniteFluid(sources, fluid)) {
                return;
            }
            int budget = server.type().capacity * 20 * 1000;
            for (FluidSource source : orderedFluidSources(sources, fluid, false)) {
                if (source.entity instanceof StorageDrive || source.pulley != null || source.suppliesInfinitely(fluid)) {
                    continue;
                }
                int amount = Math.min(drive.room(), budget);
                if (amount <= 0) {
                    break;
                }
                int moved = observedExtraction(amount, () -> fluidAmount(source.handler, fluid), () -> {
                    FluidStack extracted = source.handler.drain(fluid.copyWithAmount(amount), IFluidHandler.FluidAction.EXECUTE);
                    if (FluidStack.isSameFluidSameComponents(fluid, extracted)) {
                        return extracted.getAmount();
                    }
                    if (!extracted.isEmpty()) {
                        int restored = source.handler.fill(extracted.copy(), IFluidHandler.FluidAction.EXECUTE);
                        world.transfers.recoverFluid(server.settings().owner, extracted.copyWithAmount(extracted.getAmount() - restored));
                    }
                    return 0;
                });
                drive.store(moved);
                budget -= moved;
            }
        }
    }

    private static long fluidAmount(IFluidHandler handler, FluidStack sample) {
        long amount = 0;
        for (int tank = 0; tank < handler.getTanks(); tank++) {
            FluidStack present = handler.getFluidInTank(tank);
            if (FluidStack.isSameFluidSameComponents(present, sample)) {
                amount += present.getAmount();
            }
        }
        return amount;
    }

    private static int observedExtraction(int maximum, LongSupplier contents, IntSupplier extract) {
        long before = contents.getAsLong();
        if (before <= 0) {
            return 0;
        }
        int reported = 0;
        try {
            reported = extract.getAsInt();
        } catch (RuntimeException | LinkageError error) {
            LogUtils.getLogger().warn("Storage handler failed while transferring stock to a drive", error);
        }
        try {
            return (int) Math.clamp(before - contents.getAsLong(), 0L, maximum);
        } catch (RuntimeException | LinkageError error) {
            LogUtils.getLogger().warn("Could not verify stock transferred to a drive", error);
            return Math.clamp(reported, 0, maximum);
        }
    }

    Capacity capacity(NetworkNode server) {
        return new Capacity(itemCapacity(itemHandlers(server, true)), fluidCapacity(fluidSources(server)));
    }

    static FluidCapacity fluidCapacity(List<FluidSource> sources) {
        long used = 0, limit = 0, emptySlots = 0, slots = 0;
        for (FluidSource source : sources) {
            var shared = FluidLogisticsSupport.sharedTank(source.handler);
            long usedHere = 0, limitHere = 0;
            for (int tank = 0; tank < source.handler.getTanks(); tank++) {
                FluidStack sample = source.contents(tank);
                if (!source.infinite(tank, sample)) {
                    int amount = source.pulley == null ? sample.getAmount()
                            : ((HosePulleyFluidHandler) source.handler).getInternalTank().getFluidAmount();
                    int capacity = Math.max(amount, source.handler.getTankCapacity(tank));
                    if (capacity <= 0) {
                        continue;
                    }
                    usedHere += amount;
                    limitHere += capacity;
                    slots++;
                    if (amount == 0) {
                        emptySlots++;
                    }
                }
            }
            used += usedHere;
            // FluidLogistics reports the whole shared volume for every fluid position.
            limit += shared == null || limitHere == 0 ? limitHere : Math.max(usedHere, shared.getCapacity());
        }
        return new FluidCapacity(used, limit, emptySlots, slots);
    }

    StorageOrganizer.Result organize(NetworkNode server, UUID player) {
        if (organizing) {
            return StorageOrganizer.Result.NO_LAYOUT;
        }
        organizing = true;
        // Capability views can be cached for the whole tick, including during reentrant container callbacks.
        world.invalidateStorage();
        try {
            return StorageOrganizer.organize(scanItemHandlers(server, false), scanFluidSources(server),
                    stack -> world.transfers.recover(player, stack), stack -> world.transfers.recoverFluid(player, stack));
        } finally {
            organizing = false;
            world.invalidateStorage();
        }
    }

    static ItemCapacity itemCapacity(List<Items> handlers) {
        long usedItems = 0, itemLimit = 0, emptySlots = 0, slots = 0;
        for (Items handler : handlers) {
            long physicalSlots = 0, physicalEmpty = 0;
            Set<ListSlot> occupiedListed = new HashSet<>();
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                if (handler.infinite(slot)) {
                    continue;
                }
                ItemStack occupied = handler.inventory.getStackInSlot(slot);
                int used = occupied.getCount();
                int slotLimit = handler.getSlotLimit(slot);
                // Standard NeoForge slots report the absolute stack ceiling before applying the item's limit.
                if (slotLimit <= Item.ABSOLUTE_MAX_STACK_SIZE) {
                    int stackLimit = occupied.isEmpty() ? Item.DEFAULT_MAX_STACK_SIZE : occupied.getMaxStackSize();
                    slotLimit = Math.min(slotLimit, stackLimit);
                }
                int capacity = Math.max(used, slotLimit);
                if (capacity <= 0) {
                    continue;
                }
                usedItems += used;
                itemLimit += capacity;
                physicalSlots++;
                if (occupied.isEmpty()) {
                    physicalEmpty++;
                } else if (handler.listedSlots != null) {
                    handler.listedSlots.stream().filter(entry -> entry.matches(occupied)).forEach(occupiedListed::add);
                }
            }
            if (handler.listedSlots != null && physicalSlots > 0) {
                slots += handler.listedSlots.size();
                emptySlots += Math.min(physicalEmpty, handler.listedSlots.size() - occupiedListed.size());
            } else {
                slots += physicalSlots;
                emptySlots += physicalEmpty;
            }
        }
        return new ItemCapacity(usedItems, itemLimit, emptySlots, slots);
    }
}
