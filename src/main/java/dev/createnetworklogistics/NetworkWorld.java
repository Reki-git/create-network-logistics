package dev.createnetworklogistics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;

final class NetworkWorld extends SavedData {
    private static final String DATA_ID = "create_network_logistics";
    private final Map<UUID, NetworkNode> nodes = new LinkedHashMap<>();
    private final Map<UUID, NetworkRecord> savedNodes = new LinkedHashMap<>();
    private MinecraftServer server;
    private final Map<UUID, Vec3> positions = new HashMap<>();
    private final Set<UUID> movingNodes = new HashSet<>();
    private final Set<UUID> savedMovingNodes = new HashSet<>();
    private final Map<UUID, List<NetworkNode>> movingBeaconEdges = new HashMap<>();
    private long positionTick = Long.MIN_VALUE;
    private long movingEdgeRevision = -1;
    private long movingEdgeTick = Long.MIN_VALUE;
    private long beaconEdgeRevision = -1;
    private final Map<UUID, Removal> removals = new HashMap<>();
    private final Map<UUID, List<NetworkNode>> beaconEdges = new HashMap<>();
    private final Map<UUID, BeaconRecord> knownBeacons = new HashMap<>();
    private List<NetworkNode> beaconSnapshot = List.of();
    private List<NetworkNode> groundBeacons = List.of();
    private List<NetworkNode> groundUnifiers = List.of();
    private List<NetworkNode> movingBeacons = List.of();
    private final Map<ServerLevel, Map<Cell, List<NetworkNode>>> beaconCells = new HashMap<>();
    private final Map<ServerLevel, List<NetworkNode>> beaconsByLevel = new HashMap<>();
    private long beaconIndexRevision = -1;
    private final Map<DraftKey, SimpleContainer> drafts = new HashMap<>();
    private final Map<DraftKey, PendingCraft> pendingCrafts = new LinkedHashMap<>();
    final StorageNetwork storage = new StorageNetwork(this);
    final Transfers transfers = new Transfers(this);
    private long revision;
    private long storageRevision;
    private long beaconAdvancementRevision = -1;
    private RoutingCache groundRouting;
    private RoutingCache aircraftRouting;
    private ReverseBeaconIndex groundReverseBeaconIndex;
    private ReverseBeaconIndex aircraftReverseBeaconIndex;

    private record Removal(UUID id, String type, UUID owner, List<ItemStack> buffer, long eligibleTick) {}
    record BeaconRecord(String dimension, String label, Vec3 position, DeviceType type) {}
    private record Cell(int x, int z) {
        static int axis(double coordinate) { return (int) Math.floor(coordinate / 64); }
        static Cell of(Vec3 point) { return new Cell(axis(point.x), axis(point.z)); }
    }
    private record DraftKey(UUID terminal, UUID player) {}
    private record PendingCraft(ResourceLocation recipe, int remaining) {}
    private record RoutingCache(long revision, long tick, Routes.Topology topology) {}
    private record ReverseBeaconIndex(long revision, long tick, Map<UUID, List<NetworkNode>> edges) {}

    static NetworkWorld get(ServerLevel level) {
        NetworkWorld world = level.getServer().overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(NetworkWorld::new, NetworkWorld::load), DATA_ID);
        world.server = level.getServer();
        return world;
    }

    ServerLevel level(ResourceKey<Level> key) { return server == null ? null : server.getLevel(key); }

    void track(NetworkNode node) {
        if (server == null) {
            server = node.level().getServer();
        }
        if (removals.remove(node.id()) != null) {
            setDirty();
        }
        NetworkNode previous = nodes.get(node.id());
        NetworkRecord saved = savedNodes.get(node.id());
        if (previous != node && (previous != null && previous.active() || saved != null
                && (!saved.dimension().equals(node.level().dimension()) || !saved.pos().equals(node.pos())))) {
            node.settings().id = UUID.randomUUID();
            node.entity().setChanged();
        }
        if (nodes.put(node.id(), node) != node) {
            positions.remove(node.id());
            if (WorldPositions.inSubLevel(node.level(), Vec3.atCenterOf(node.pos()))) {
                movingNodes.add(node.id());
            } else {
                movingNodes.remove(node.id());
                if (node.type().family == DeviceType.Family.BEACON) {
                    rememberBeacon(node, Vec3.atCenterOf(node.pos()));
                }
            }
            if (node.type().powered()) {
                updateRecord(node, null, true);
            }
            invalidateRoutes();
            if (node.type().family == DeviceType.Family.SERVER) {
                invalidateStorage();
            }
        }
    }

    void rememberServer(PoweredNode node) {
        rememberServer(node, node.online() ? new NetworkRecord.Stock(storage.stock(node), storage.fluids(node)) : null);
    }

    void rememberServer(PoweredNode node, NetworkRecord.Stock stock) {
        if (node.type().family == DeviceType.Family.SERVER) {
            updateRecord(node, stock, true);
        }
    }

    void updateRelay(PoweredNode node, boolean settingsChanged) {
        if (isRelay(node.type().family)) {
            updateRecord(node, null, settingsChanged);
        }
    }

    private void updateRecord(NetworkNode node, NetworkRecord.Stock currentStock, boolean settingsChanged) {
        if (nodes.get(node.id()) != node || node.entity().isRemoved()) {
            return;
        }
        var previous = savedNodes.get(node.id());
        var stock = currentStock != null ? currentStock : previous != null ? previous.stock() : NetworkRecord.Stock.EMPTY;
        CompoundTag configuration;
        if (settingsChanged || previous == null) {
            configuration = new CompoundTag();
            node.settings().write(configuration);
        } else {
            configuration = previous.configuration();
        }
        boolean moving = moving(node);
        Vec3 point;
        if (moving && isRelay(node.type().family)) {
            point = previous != null && previous.moving() ? previous.location() : Vec3.atCenterOf(node.pos());
        } else {
            point = position(node);
        }
        boolean working = node instanceof PoweredNode powered ? powered.working() : node.online();
        float rpm = node instanceof PoweredNode powered ? powered.getSpeed() : working ? 256 : 0;
        var state = new NetworkRecord.State(node.type(), node.level().dimension(), node.pos(), point, moving, rpm, working, configuration);
        if (previous == null || !previous.matches(state, stock)) {
            if (isRelay(node.type().family) && (previous == null || previous.routingChanged(state))) {
                invalidateRoutes();
            }
            if (previous == null) {
                savedNodes.put(node.id(), new NetworkRecord(this, state, stock));
            } else {
                previous.update(state, stock);
            }
            if (state.moving()) {
                savedMovingNodes.add(node.id());
            } else {
                savedMovingNodes.remove(node.id());
            }
            setDirty();
        }
    }

    private static boolean isRelay(DeviceType.Family family) {
        return family == DeviceType.Family.ROUTER || family == DeviceType.Family.BEACON;
    }

    void unload(PoweredNode node) {
        if (nodes.get(node.id()) == node) {
            if (node.type().family == DeviceType.Family.SERVER) {
                rememberServer(node);
            } else if (moving(node)) {
                var relay = savedNodes.get(node.id());
                if (relay != null) {
                    position(relay);
                }
            }
            nodes.remove(node.id());
            positions.remove(node.id());
            movingNodes.remove(node.id());
            storage.forget(node.id());
            invalidateRoutes();
            invalidateStorage();
        }
    }

    void rememberBeaconName(NetworkNode node) {
        BeaconRecord remembered = knownBeacons.get(node.id());
        if (remembered != null) {
            rememberBeacon(node, remembered.position);
        }
    }

    private void rememberBeacon(NetworkNode node, Vec3 position) {
        BeaconRecord record = new BeaconRecord(node.level().dimension().location().toString(),
                NetworkMenu.display(node).getString(), position, node.type());
        if (!record.equals(knownBeacons.put(node.id(), record))) {
            setDirty();
        }
    }

    void remove(NetworkNode node, boolean moving) {
        if (nodes.remove(node.id(), node)) {
            positions.remove(node.id());
            movingNodes.remove(node.id());
        }
        if (savedNodes.remove(node.id()) != null) {
            savedMovingNodes.remove(node.id());
            setDirty();
        }
        if (!moving) {
            var buffer = new ArrayList<ItemStack>();
            if (node instanceof PassiveNode ticker && ticker.tickerInventory() != null) {
                var packages = ticker.tickerInventory();
                for (int slot = 0; slot < packages.getSlots(); slot++) {
                    var box = packages.getStackInSlot(slot);
                    if (!box.isEmpty()) {
                        buffer.add(box.copy());
                    }
                }
            }
            removals.put(node.id(), new Removal(node.id(), node.type().id, node.settings().owner, buffer,
                    node.level().getServer().overworld().getGameTime() + 2));
            setDirty();
        }
        storage.forget(node.id());
        invalidateStorage();
        invalidateRoutes();
    }

    private void finishRemovals(long now) {
        var iterator = removals.values().iterator();
        while (iterator.hasNext()) {
            Removal removal = iterator.next();
            if (now < removal.eligibleTick) {
                continue;
            }
            iterator.remove();
            UUID id = removal.id;
            knownBeacons.remove(id);
            if (DeviceType.CRAFTING_NETWORK_TERMINAL.id.equals(removal.type)) {
                var draftsIterator = drafts.entrySet().iterator();
                while (draftsIterator.hasNext()) {
                    var draft = draftsIterator.next();
                    if (draft.getKey().terminal.equals(id)) {
                        for (var item : draft.getValue().removeAllItems()) {
                            transfers.recover(draft.getKey().player, item);
                        }
                        draftsIterator.remove();
                        pendingCrafts.remove(draft.getKey());
                    }
                }
            }
            transfers.nodeRemoved(id);
            removal.buffer.forEach(item -> transfers.recover(removal.owner, item));
            invalidateRoutes();
            setDirty();
        }
    }

    NetworkNode node(UUID id) {
        NetworkRecord saved = savedNodes.get(id);
        if (saved != null && isRelay(saved.type().family)) {
            return saved.active() ? saved : null;
        }
        NetworkNode node = nodes.get(id);
        return node != null && node.active() ? node : null;
    }

    boolean loaded(UUID id) {
        var live = nodes.get(id);
        return live != null && live.active();
    }

    List<NetworkNode> nodes(DeviceType.Family family) {
        if (isRelay(family)) {
            return savedNodes.values().stream().filter(saved -> saved.type().family == family && saved.active())
                    .map(NetworkNode.class::cast).toList();
        }
        return nodes.values().stream().filter(n -> n.type().family == family && n.active()).toList();
    }

    NetworkRecord frozenServer(UUID id) {
        var live = nodes.get(id);
        var saved = savedNodes.get(id);
        return (live == null || !live.active()) && saved != null && saved.type().family == DeviceType.Family.SERVER
                && saved.active() ? saved : null;
    }

    List<NetworkRecord> frozenServers() {
        return savedNodes.values().stream().filter(saved -> saved.type().family == DeviceType.Family.SERVER
                && frozenServer(saved.id()) == saved).toList();
    }

    Vec3 position(NetworkNode node) {
        if (node instanceof NetworkRecord saved) {
            var live = saved.moving() ? nodes.get(saved.id()) : null;
            if (live != null) {
                Vec3 point = position(live);
                if (saved.updateLocation(point)) {
                    setDirty();
                }
            }
            return saved.location();
        }
        if (!moving(node)) {
            return Vec3.atCenterOf(node.pos());
        }
        long now = node.level().getServer().overworld().getGameTime();
        if (positionTick != now) {
            positions.clear();
            positionTick = now;
        }
        return positions.computeIfAbsent(node.id(), id -> {
            Vec3 point = node.location();
            if (node.type().family == DeviceType.Family.BEACON && (now % 20 == 0 || !knownBeacons.containsKey(id))) {
                rememberBeacon(node, point);
            }
            return point;
        });
    }

    boolean moving(NetworkNode node) { return node instanceof NetworkRecord saved ? saved.moving() : movingNodes.contains(node.id()); }
    boolean hasMovingNodes() {
        return !movingNodes.isEmpty() || !savedMovingNodes.isEmpty();
    }
    boolean hasMovingBeacons() {
        indexBeacons();
        return movingBeacons.stream().anyMatch(beacon -> movingNodes.contains(beacon.id()));
    }
    void invalidateRoutes() { revision++; }

    Routes.Topology routing(boolean aircraft) {
        long tick = aircraft && !movingNodes.isEmpty() ? server.overworld().getGameTime() : Long.MIN_VALUE;
        var cache = aircraft ? aircraftRouting : groundRouting;
        if (cache == null || cache.revision() != revision || cache.tick() != tick) {
            cache = new RoutingCache(revision, tick, Routes.topology(this, aircraft));
            if (aircraft) {
                aircraftRouting = cache;
            } else {
                groundRouting = cache;
            }
        }
        return cache.topology();
    }

    long revision() { return revision; }
    void invalidateStorage() { storageRevision++; }
    long storageRevision() { return storageRevision; }

    List<NetworkNode> beaconEdges(NetworkNode source, boolean aircraft) {
        if (!source.active()) {
            return List.of();
        }
        if (aircraft && hasMovingNodes()) {
            indexBeacons();
            if (!movingBeacons.isEmpty()) {
                long now = hasMovingBeacons() ? server.overworld().getGameTime() : Long.MIN_VALUE;
                if (movingEdgeRevision != revision || movingEdgeTick != now) {
                    movingBeaconEdges.clear();
                    movingEdgeRevision = revision;
                    movingEdgeTick = now;
                }
                return movingBeaconEdges.computeIfAbsent(source.id(), id -> {
                    if (moving(source)) {
                        return beaconSnapshot.stream().filter(target -> edge(source, target)).toList();
                    }
                    var combined = new ArrayList<>(groundBeaconEdges(source));
                    movingBeacons.stream().filter(target -> edge(source, target)).forEach(combined::add);
                    return List.copyOf(combined);
                }).stream().filter(NetworkNode::active).toList();
            }
        }
        return moving(source) ? List.of() : groundBeaconEdges(source);
    }

    private List<NetworkNode> groundBeaconEdges(NetworkNode source) {
        if (beaconEdgeRevision != revision) {
            beaconEdges.clear();
            beaconEdgeRevision = revision;
        }
        return beaconEdges.computeIfAbsent(source.id(), id -> nearbyBeacons(source).stream()
                .filter(target -> edge(source, target)).toList()).stream().filter(NetworkNode::active).toList();
    }

    private boolean edge(NetworkNode source, NetworkNode target) {
        return target.active() && signalLink(source, target);
    }

    boolean signalLink(NetworkNode source, NetworkNode target) {
        if (source.id().equals(target.id()) || !source.online() || !target.online()) {
            return false;
        }
        boolean sameDimension = source.level() == target.level();
        boolean geometry = sameDimension && !source.type().mergesBeaconNetworks() && !target.type().mergesBeaconNetworks();
        return Routes.beaconSignal(source.type(), geometry ? position(source) : Vec3.ZERO,
                target.type(), geometry ? position(target) : Vec3.ZERO, sameDimension);
    }

    boolean unifiesBeaconNetworks() {
        indexBeacons();
        return !groundUnifiers.isEmpty() || movingBeacons.stream().anyMatch(node -> node.type().mergesBeaconNetworks() && node.online());
    }

    Map<UUID, BeaconRecord> knownBeacons() {
        return java.util.Collections.unmodifiableMap(knownBeacons);
    }

    List<NetworkNode> reverseBeaconEdges(NetworkNode target, boolean aircraft) {
        indexBeacons();
        boolean includeAircraft = aircraft && hasMovingNodes();
        long tick = includeAircraft && hasMovingBeacons() ? server.overworld().getGameTime() : Long.MIN_VALUE;
        var index = includeAircraft ? aircraftReverseBeaconIndex : groundReverseBeaconIndex;
        if (index == null || index.revision() != revision || index.tick() != tick) {
            var edges = new HashMap<UUID, List<NetworkNode>>();
            for (NetworkNode beacon : includeAircraft ? beaconSnapshot : groundBeacons) {
                for (NetworkNode neighbour : beaconEdges(beacon, includeAircraft)) {
                    edges.computeIfAbsent(neighbour.id(), ignored -> new ArrayList<>()).add(beacon);
                }
            }
            index = new ReverseBeaconIndex(revision, tick, edges);
            if (includeAircraft) {
                aircraftReverseBeaconIndex = index;
            } else {
                groundReverseBeaconIndex = index;
            }
        }
        return index.edges().getOrDefault(target.id(), List.of()).stream().filter(NetworkNode::active).toList();
    }

    private void indexBeacons() {
        if (beaconIndexRevision == revision) {
            return;
        }
        beaconIndexRevision = revision;
        beaconSnapshot = nodes(DeviceType.Family.BEACON);
        movingBeacons = beaconSnapshot.stream().filter(this::moving).toList();
        groundBeacons = beaconSnapshot.stream().filter(beacon -> !moving(beacon)).toList();
        groundUnifiers = groundBeacons.stream().filter(beacon -> beacon.type().mergesBeaconNetworks() && beacon.online()).toList();
        beaconCells.clear();
        beaconsByLevel.clear();
        for (NetworkNode beacon : groundBeacons) {
            if (beacon.type().visibleBeacon() && beacon.online()) {
                beaconsByLevel.computeIfAbsent(beacon.level(), ignored -> new ArrayList<>()).add(beacon);
                beaconCells.computeIfAbsent(beacon.level(), ignored -> new HashMap<>())
                        .computeIfAbsent(Cell.of(position(beacon)), ignored -> new ArrayList<>()).add(beacon);
            }
        }
    }

    private List<NetworkNode> nearbyBeacons(NetworkNode source) {
        indexBeacons();
        if (source.type().mergesBeaconNetworks()) {
            return groundBeacons;
        }
        if (source.type() == DeviceType.DIMENSIONAL_BEACON) {
            return groundBeacons.stream().filter(target -> target.level() == source.level()
                    || target.type() == DeviceType.DIMENSIONAL_BEACON || target.type() == DeviceType.CREATIVE_BEACON).toList();
        }
        List<NetworkNode> sameLevel = beaconsByLevel.getOrDefault(source.level(), List.of());
        if (Double.isInfinite(source.type().range)) {
            return sameLevel;
        }
        Vec3 center = position(source);
        double half = source.type().range / 2;
        int x1 = Cell.axis(center.x - half), x2 = Cell.axis(center.x + half);
        int z1 = Cell.axis(center.z - half), z2 = Cell.axis(center.z + half);
        var nearby = new ArrayList<>(groundUnifiers);
        if ((x2 - x1 + 1) * (z2 - z1 + 1) >= sameLevel.size()) {
            nearby.addAll(sameLevel);
        } else {
            Map<Cell, List<NetworkNode>> cells = beaconCells.getOrDefault(source.level(), Map.of());
            for (int x = x1; x <= x2; x++) {
                for (int z = z1; z <= z2; z++) {
                    nearby.addAll(cells.getOrDefault(new Cell(x, z), List.of()));
                }
            }
        }
        return nearby;
    }

    SimpleContainer draft(UUID terminal, UUID player) {
        return drafts.computeIfAbsent(new DraftKey(terminal, player), key -> configuredDraft());
    }

    void continueCraft(UUID terminal, UUID player, ResourceLocation recipe, int remaining) {
        pendingCrafts.put(new DraftKey(terminal, player), new PendingCraft(recipe, remaining));
        setDirty();
    }

    private SimpleContainer configuredDraft() {
        SimpleContainer inventory = new SimpleContainer(9);
        inventory.addListener(unused -> setDirty());
        return inventory;
    }

    void tick(ServerLevel overworld) {
        long now = overworld.getGameTime();
        finishRemovals(now);
        if (now % 20 == 0) {
            var iterator = nodes.entrySet().iterator();
            boolean changed = false;
            while (iterator.hasNext()) {
                var entry = iterator.next();
                if (!entry.getValue().active()) {
                    if (entry.getValue() instanceof PoweredNode powered && powered.type().family == DeviceType.Family.SERVER) {
                        rememberServer(powered);
                        storage.forget(entry.getKey());
                    }
                    positions.remove(entry.getKey());
                    movingNodes.remove(entry.getKey());
                    iterator.remove();
                    changed = true;
                }
            }
            if (changed) {
                invalidateRoutes();
                invalidateStorage();
            }
        }
        if (beaconAdvancementRevision != revision || now % 20 == 0 || hasMovingNodes() && hasMovingBeacons()) {
            beaconAdvancementRevision = revision;
            NetworkAdvancements.checkBeaconLinks(this, overworld);
        }
        transfers.tick(overworld, now);
        if (now % 5 == 0 && !pendingCrafts.isEmpty()) {
            var iterator = pendingCrafts.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                DraftKey key = entry.getKey();
                var player = overworld.getServer().getPlayerList().getPlayer(key.player);
                if (player == null || transfers.draftPending(key.terminal, key.player)) {
                    continue;
                }
                var grid = drafts.get(key);
                if (grid != null) {
                    var craft = entry.getValue();
                    CraftingPlanner.finishBatch(player, grid, craft.recipe(), craft.remaining());
                }
                iterator.remove();
                setDirty();
            }
        }
    }

    private static NetworkWorld load(CompoundTag root, HolderLookup.Provider access) {
        NetworkWorld world = new NetworkWorld();
        for (Tag raw : root.getList("Removals", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            if (!entry.hasUUID("Id")) {
                continue;
            }
            List<ItemStack> buffer = new ArrayList<>();
            for (Tag item : entry.getList("Buffer", Tag.TAG_COMPOUND)) {
                ItemStack.parse(access, item).ifPresent(buffer::add);
            }
            UUID id = entry.getUUID("Id");
            world.removals.put(id, new Removal(id, entry.getString("Type"), NetworkNode.Settings.uuid(entry, "Owner"), buffer,
                    entry.getLong("EligibleTick")));
        }
        for (Tag raw : root.getList("KnownBeacons", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            if (entry.hasUUID("Id")) {
                world.knownBeacons.put(entry.getUUID("Id"), new BeaconRecord(entry.getString("Dimension"), entry.getString("Label"),
                        new Vec3(entry.getDouble("X"), entry.getDouble("Y"), entry.getDouble("Z")),
                        java.util.Arrays.stream(DeviceType.values()).filter(type -> type.id.equals(entry.getString("Type")))
                                .findFirst().orElse(null)));
            }
        }
        for (Tag raw : root.getList("SavedNodes", Tag.TAG_COMPOUND)) {
            var saved = NetworkRecord.read(world, (CompoundTag) raw, access);
            if (saved != null) {
                world.savedNodes.put(saved.id(), saved);
                if (saved.moving()) {
                    world.savedMovingNodes.add(saved.id());
                }
            }
        }
        for (Tag raw : root.getList("Drafts", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) raw;
            if (entry.hasUUID("Terminal") && entry.hasUUID("Player")) {
                var inventory = world.draft(entry.getUUID("Terminal"), entry.getUUID("Player"));
                net.minecraft.world.ContainerHelper.loadAllItems(entry, inventory.getItems(), access);
            }
        }
        world.transfers.load(root, access);
        for (Tag raw : root.getList("PendingCrafts", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            ResourceLocation recipe = ResourceLocation.tryParse(entry.getString("Recipe"));
            if (recipe != null && entry.hasUUID("Terminal") && entry.hasUUID("Player")) {
                int remaining = entry.contains("Remaining") ? entry.getInt("Remaining") : -1;
                world.pendingCrafts.put(new DraftKey(entry.getUUID("Terminal"), entry.getUUID("Player")), new PendingCraft(recipe, remaining));
            }
        }
        return world;
    }

    @Override
    public CompoundTag save(CompoundTag root, HolderLookup.Provider access) {
        ListTag removed = new ListTag();
        removals.values().forEach(removal -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("Id", removal.id);
            entry.putString("Type", removal.type);
            entry.putLong("EligibleTick", removal.eligibleTick);
            NetworkNode.Settings.put(entry, "Owner", removal.owner);
            ListTag buffer = new ListTag();
            removal.buffer.forEach(item -> buffer.add(item.save(access)));
            entry.put("Buffer", buffer);
            removed.add(entry);
        });
        root.put("Removals", removed);
        ListTag known = new ListTag();
        knownBeacons.forEach((id, beacon) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("Id", id);
            entry.putString("Dimension", beacon.dimension);
            entry.putString("Label", beacon.label);
            if (beacon.type != null) {
                entry.putString("Type", beacon.type.id);
            }
            entry.putDouble("X", beacon.position.x);
            entry.putDouble("Y", beacon.position.y);
            entry.putDouble("Z", beacon.position.z);
            known.add(entry);
        });
        root.put("KnownBeacons", known);
        var snapshots = new ListTag();
        savedNodes.values().forEach(node -> snapshots.add(node.save(access)));
        root.put("SavedNodes", snapshots);
        ListTag grid = new ListTag();
        drafts.forEach((key, inventory) -> {
            if (!inventory.isEmpty()) {
                var entry = new CompoundTag();
                entry.putUUID("Terminal", key.terminal);
                entry.putUUID("Player", key.player);
                net.minecraft.world.ContainerHelper.saveAllItems(entry, inventory.getItems(), access);
                grid.add(entry);
            }
        });
        root.put("Drafts", grid);
        ListTag crafting = new ListTag();
        pendingCrafts.forEach((key, craft) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("Terminal", key.terminal);
            entry.putUUID("Player", key.player);
            entry.putString("Recipe", craft.recipe().toString());
            entry.putInt("Remaining", craft.remaining());
            crafting.add(entry);
        });
        root.put("PendingCrafts", crafting);
        transfers.save(root, access);
        return root;
    }

}
