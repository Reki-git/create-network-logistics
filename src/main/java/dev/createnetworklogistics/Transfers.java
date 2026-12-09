package dev.createnetworklogistics;

import com.simibubi.create.content.logistics.box.PackageItem;
import dev.createnetworklogistics.StorageNetwork.Withdrawal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.SimpleContainer;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import net.neoforged.neoforge.items.ItemHandlerHelper;

final class Transfers {
    enum Kind {ITEMS, FLUIDS, PACKAGE}

    record Endpoint(UUID device, UUID player, UUID router) {
        static Endpoint node(NetworkNode node) { return new Endpoint(node.id(), null, null); }
        static Endpoint player(ServerPlayer player, NetworkNode router, NetworkNode terminal) {
            return new Endpoint(terminal == null ? null : terminal.id(), player.getUUID(), router.id());
        }

        private CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            NetworkNode.Settings.put(tag, "Device", device);
            NetworkNode.Settings.put(tag, "Player", player);
            NetworkNode.Settings.put(tag, "Router", router);
            return tag;
        }

        private static Endpoint load(CompoundTag tag) {
            return new Endpoint(NetworkNode.Settings.uuid(tag, "Device"), NetworkNode.Settings.uuid(tag, "Player"),
                    NetworkNode.Settings.uuid(tag, "Router"));
        }
    }

    private static final class Job {
        UUID id = UUID.randomUUID();
        final Kind kind;
        final Endpoint source;
        final Endpoint target;
        final UUID responsible;
        final long created;
        ItemStack item;
        FluidStack fluid;
        ItemStack originalContainer = ItemStack.EMPTY;
        int waited;
        int stage;
        int bufferSlot = -1;
        double work;
        boolean returning;
        boolean admitted;
        boolean pinned;
        UUID blockedRouter;
        boolean returnBucketToServer;
        boolean generatedStock;
        boolean generatedContainer;
        NetworkMenu cursorMenu;
        UUID draft;
        int draftSlot;
        List<UUID> route = List.of();

        Job(Kind kind, Endpoint source, Endpoint target, UUID responsible, ItemStack item, FluidStack fluid, long created) {
            this.kind = kind;
            this.source = source;
            this.target = target;
            this.responsible = responsible;
            this.item = item;
            this.fluid = fluid;
            this.created = created;
        }

        double units() {
            if (kind == Kind.FLUIDS) {
                return Math.max(1, Math.ceil(fluid.getAmount() / 1000d));
            }
            if (kind == Kind.PACKAGE) {
                return 1;
            }
            return Math.max(1, Math.ceil(item.getCount() / (double) item.getMaxStackSize()));
        }

        int amount() { return kind == Kind.FLUIDS ? fluid.getAmount() : item.getCount(); }
        int slotLimit() { return kind == Kind.FLUIDS ? 9_000 : kind == Kind.PACKAGE ? 1 : itemSlotLimit(item); }
        boolean sharesSlot(Job other) {
            return kind == other.kind && switch (kind) {
                case ITEMS -> ItemStack.isSameItemSameComponents(item, other.item);
                case FLUIDS -> FluidStack.isSameFluidSameComponents(fluid, other.fluid);
                case PACKAGE -> false;
            };
        }
    }

    private static final class Budget {
        long time = Long.MIN_VALUE;
        double remaining;

        void refresh(long now, double rate) {
            if (time == now) {
                return;
            }
            remaining = rate > 0 ? rate + (time == now - 1 ? remaining - Math.floor(remaining) : 0) : 0;
            time = now;
        }
    }

    private final NetworkWorld world;
    private final Map<UUID, Job> jobs = new LinkedHashMap<>();
    private final Map<UUID, Map<Integer, List<Job>>> buffers = new HashMap<>();
    private final Map<UUID, Budget> budgets = new HashMap<>();
    private final Map<UUID, Long> packageSteps = new HashMap<>();
    private final Map<UUID, List<ItemStack>> recovery = new HashMap<>();
    private final Map<UUID, List<FluidStack>> fluidRecovery = new HashMap<>();
    private final Map<UUID, Long> lastReceived = new HashMap<>();
    private final Map<UUID, Long> lastSent = new HashMap<>();

    Transfers(NetworkWorld world) {
        this.world = world;
    }

    boolean canQueue(UUID owner) {
        return queueSpace(owner) > 0;
    }

    int queueSpace(UUID owner) {
        int global = Math.max(0, 4096 - jobs.size());
        return owner == null ? global : Math.min(global, Math.max(0, 64 - playerJobs(owner)));
    }

    boolean add(Kind kind, Endpoint source, Endpoint target, UUID responsible, ItemStack item, FluidStack fluid,
                List<NetworkNode> path, ServerLevel level) {
        return add(kind, source, target, responsible, item, fluid, path, level, null, false);
    }

    boolean withdrawItems(Endpoint source, Endpoint target, Withdrawal<ItemStack> item, List<NetworkNode> path,
                          ServerLevel level, NetworkMenu cursorMenu) {
        return add(Kind.ITEMS, source, target, target.player, item.stack(), FluidStack.EMPTY, path, level, cursorMenu, item.virtual());
    }

    private boolean add(Kind kind, Endpoint source, Endpoint target, UUID responsible, ItemStack item, FluidStack fluid,
                        List<NetworkNode> path, ServerLevel level, NetworkMenu cursorMenu, boolean generatedStock) {
        if (path.isEmpty() || !canQueue(responsible) || (kind == Kind.FLUIDS ? fluid.isEmpty() : item.isEmpty())) {
            return false;
        }
        Job job = new Job(kind, source, target, responsible, item.copy(), fluid.copy(), level.getServer().overworld().getGameTime());
        job.cursorMenu = cursorMenu;
        job.generatedStock = generatedStock;
        enqueue(job, path);
        return true;
    }

    void fillDraft(Endpoint source, Endpoint target, UUID draft, int slot, Withdrawal<ItemStack> item, List<NetworkNode> path, ServerLevel level) {
        Job job = new Job(Kind.ITEMS, source, target, target.player, item.stack(), FluidStack.EMPTY,
                level.getServer().overworld().getGameTime());
        job.generatedStock = item.virtual();
        job.draft = draft;
        job.draftSlot = slot;
        enqueue(job, path);
    }

    void fluidContainer(Endpoint source, Endpoint target, UUID owner, Withdrawal<FluidStack> fluid, ItemStack result,
                        Withdrawal<ItemStack> original, boolean returnBucketToServer, NetworkMenu cursorMenu,
                        List<NetworkNode> path, ServerLevel level) {
        Job job = new Job(Kind.FLUIDS, source, target, owner, result, fluid.stack(), level.getServer().overworld().getGameTime());
        job.generatedStock = fluid.virtual();
        job.originalContainer = original.stack();
        job.generatedContainer = original.virtual();
        job.returnBucketToServer = returnBucketToServer;
        job.cursorMenu = cursorMenu;
        enqueue(job, path);
    }

    private void enqueue(Job job, List<NetworkNode> path) {
        pin(job, path);
        jobs.put(job.id, job);
        world.setDirty();
    }

    private void pin(Job job, List<NetworkNode> path) {
        job.pinned = true;
        job.stage = 0;
        job.work = 0;
        job.route = path.stream().map(NetworkNode::id).toList();
        job.admitted = false;
        int slot = availableSlot(job, path.getFirst());
        if (slot >= 0) {
            occupy(job, slot);
        }
    }

    boolean awaitingCursor(NetworkMenu menu) {
        return jobs.values().stream().anyMatch(job -> job.cursorMenu == menu && !job.returning);
    }

    void closeCursor(NetworkMenu menu) {
        for (var job : jobs.values()) {
            if (job.cursorMenu == menu) {
                job.cursorMenu = null;
            }
        }
    }

    boolean draftPending(UUID terminal, UUID player) {
        return jobs.values().stream().anyMatch(job -> terminal.equals(job.draft) && player.equals(job.target.player));
    }

    record Buffered(UUID id, ItemStack item, FluidStack fluid, int count) {}

    List<Buffered> routerBuffer(NetworkNode router) {
        return buffers.getOrDefault(router.id(), Map.of()).entrySet().stream().sorted(Map.Entry.comparingByKey()).map(entry -> {
            var occupants = entry.getValue();
            var first = occupants.getFirst();
            return new Buffered(first.id, first.kind == Kind.FLUIDS ? ItemStack.EMPTY : first.item.copyWithCount(1),
                    first.fluid.copy(), occupants.stream().mapToInt(Job::amount).sum());
        }).toList();
    }

    int routerUsed(NetworkNode router) {
        return buffers.getOrDefault(router.id(), Map.of()).size();
    }

    Map<UUID, Integer> bufferOccupancy() {
        var counts = new HashMap<UUID, Integer>();
        buffers.forEach((router, slots) -> counts.put(router, slots.size()));
        return counts;
    }

    private int availableSlot(Job job, NetworkNode router) {
        UUID id = router.id();
        if (id.equals(job.blockedRouter)) {
            if (!world.loaded(id)) {
                return -1;
            }
            job.blockedRouter = null;
            world.setDirty();
        }
        var slots = buffers.getOrDefault(id, Map.of());
        int empty = -1;
        for (int i = 0; i < router.type().capacity; i++) {
            var present = slots.get(i);
            if (present == null) {
                if (empty < 0) {
                    empty = i;
                }
            } else if (job.sharesSlot(present.getFirst()) && job.amount() + present.stream().mapToInt(Job::amount).sum() <= job.slotLimit()) {
                return i;
            }
        }
        if (empty < 0 && !world.loaded(id)) {
            job.blockedRouter = id;
            world.setDirty();
        }
        return empty;
    }

    private void occupy(Job job, int slot) {
        buffers.computeIfAbsent(job.route.get(job.stage), id -> new HashMap<>())
                .computeIfAbsent(slot, index -> new ArrayList<>()).add(job);
        job.bufferSlot = slot;
        job.admitted = true;
    }

    private void release(Job job) {
        if (!job.admitted || job.bufferSlot < 0) {
            return;
        }
        UUID router = job.route.get(job.stage);
        var slots = buffers.get(router);
        var occupants = slots.get(job.bufferSlot);
        occupants.remove(job);
        if (occupants.isEmpty()) {
            slots.remove(job.bufferSlot);
        }
        if (slots.isEmpty()) {
            buffers.remove(router);
        }
        job.bufferSlot = -1;
        job.admitted = false;
    }

    private static boolean atRouter(Job job, UUID router) {
        return job.pinned && !job.returning && job.admitted && job.stage < job.route.size() && router.equals(job.route.get(job.stage));
    }

    private boolean routerRoom(NetworkNode router) {
        return routerUsed(router) < router.type().capacity;
    }

    boolean packageRoom(List<NetworkNode> path) {
        return !path.isEmpty() && path.stream().allMatch(this::routerRoom);
    }

    ItemStack takeFromRouter(NetworkNode router, UUID id, int amount) {
        Job job = jobs.get(id);
        if (job == null || job.kind == Kind.FLUIDS || amount <= 0 || !atRouter(job, router.id())
                || routerUsed(router) < router.type().capacity) {
            return ItemStack.EMPTY;
        }
        var occupants = buffers.get(router.id()).get(job.bufferSlot);
        var sample = job.item.copyWithCount(1);
        int count = 0;
        for (var occupant : List.copyOf(occupants)) {
            int requested = Math.min(amount, sample.getMaxStackSize()) - count;
            count += occupant.item.split(requested).getCount();
            if (occupant.item.isEmpty()) {
                release(occupant);
                jobs.remove(occupant.id);
            }
            if (count >= Math.min(amount, sample.getMaxStackSize())) {
                break;
            }
        }
        world.setDirty();
        return sample.copyWithCount(count);
    }

    record Progress(int pending, double completed, long deliveredAt) {}

    Progress progress(UUID player, boolean toServer) {
        double done = 0;
        int count = 0;
        for (Job job : jobs.values()) {
            if (player.equals(job.responsible) && (job.target.player == null) == toServer) {
                if (!job.route.isEmpty()) {
                    done += (job.stage + job.work / job.units()) / job.route.size();
                }
                count++;
            }
        }
        long deliveredAt = (toServer ? lastSent : lastReceived).getOrDefault(player, 0L);
        return new Progress(count, count == 0 ? 0 : done / count, deliveredAt);
    }

    SimpleContainer projectedInventory(ServerPlayer player) {
        var actual = player.getInventory().items;
        var projected = new SimpleContainer(actual.stream().map(ItemStack::copy).toArray(ItemStack[]::new));
        for (Job job : jobs.values()) {
            if (player.getUUID().equals(job.target.player) && job.draft == null && !job.returning && job.kind != Kind.PACKAGE) {
                projected.addItem(job.item.copy());
            }
        }
        return projected;
    }

    int playerJobs(UUID player) {
        return (int) jobs.values().stream().filter(job -> player.equals(job.responsible)).count();
    }

    long queuedFor(UUID target, ItemStack stack) {
        return jobs.values().stream().filter(job -> target.equals(job.target.device) && job.kind == Kind.ITEMS
                && ItemStack.isSameItemSameComponents(job.item, stack)).mapToLong(job -> job.item.getCount()).sum();
    }

    int queuedFor(UUID target, FluidStack fluid) {
        return jobs.values().stream().filter(job -> !job.returning && target.equals(job.target.device) && job.kind == Kind.FLUIDS
                && FluidStack.isSameFluidSameComponents(job.fluid, fluid)).mapToInt(job -> job.fluid.getAmount()).sum();
    }

    Map<StorageNetwork.StackKey, Long> pendingWithdrawals(UUID server, UUID player) {
        var counts = new LinkedHashMap<StorageNetwork.StackKey, Long>();
        for (var job : jobs.values()) {
            if (!job.returning && job.kind == Kind.ITEMS && server.equals(job.source.device) && player.equals(job.target.player)) {
                counts.merge(new StorageNetwork.StackKey(job.item.copyWithCount(1)), (long) job.item.getCount(), Long::sum);
            }
        }
        return counts;
    }

    void recover(UUID owner, ItemStack item) {
        if (!item.isEmpty()) {
            recovery.computeIfAbsent(owner == null ? new UUID(0, 0) : owner, ignored -> new ArrayList<>()).add(item.copy());
            world.setDirty();
        }
    }

    void claim(ServerPlayer player) {
        List<ItemStack> items = recovery.get(player.getUUID());
        if (items == null) {
            return;
        }
        var inventory = player.getInventory();
        for (var iterator = items.iterator(); iterator.hasNext();) {
            ItemStack stack = iterator.next();
            int before = inventoryAmount(player, stack);
            int count = stack.isDamaged() ? Math.min(stack.getCount(), stack.getMaxStackSize()) : stack.getCount();
            try {
                inventory.add(stack.copyWithCount(count));
            } finally {
                // Creative inventory insertion may discard an unplaced stack and still report success.
                int inserted = Math.clamp(inventoryAmount(player, stack) - before, 0, count);
                if (inserted > 0) {
                    stack.shrink(inserted);
                    world.setDirty();
                }
                if (stack.isEmpty()) {
                    iterator.remove();
                }
            }
        }
        if (items.isEmpty()) {
            recovery.remove(player.getUUID());
        }
    }

    private static int inventoryAmount(ServerPlayer player, ItemStack sample) {
        var inventory = player.getInventory();
        int amount = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack present = inventory.getItem(slot);
            if (ItemStack.isSameItemSameComponents(sample, present)) {
                amount += present.getCount();
            }
        }
        return amount;
    }

    ItemStack claimFluid(ServerPlayer player, ItemStack carried) {
        var recovered = fluidRecovery.get(player.getUUID());
        if (carried.getCount() != 1 || recovered == null) {
            return carried;
        }
        var container = carried.copy().getCapability(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.ITEM);
        if (container == null) {
            return carried;
        }
        for (var iterator = recovered.iterator(); iterator.hasNext();) {
            FluidStack fluid = iterator.next();
            long before = amountIn(container, fluid);
            container.fill(fluid.copy(), FluidAction.EXECUTE);
            int inserted = (int) Math.clamp(amountIn(container, fluid) - before, 0L, fluid.getAmount());
            fluid.shrink(inserted);
            if (fluid.isEmpty()) {
                iterator.remove();
            }
            if (inserted > 0) {
                world.setDirty();
                break;
            }
        }
        if (recovered.isEmpty()) {
            fluidRecovery.remove(player.getUUID());
        }
        return container.getContainer();
    }

    private static long amountIn(IFluidHandler container, FluidStack sample) {
        long amount = 0;
        for (int tank = 0; tank < container.getTanks(); tank++) {
            FluidStack present = container.getFluidInTank(tank);
            if (FluidStack.isSameFluidSameComponents(sample, present)) {
                amount += present.getAmount();
            }
        }
        return amount;
    }

    void recoverFluid(UUID owner, FluidStack fluid) {
        if (!fluid.isEmpty()) {
            fluidRecovery.computeIfAbsent(owner == null ? new UUID(0, 0) : owner, ignored -> new ArrayList<>()).add(fluid.copy());
            world.setDirty();
        }
    }

    void nodeRemoved(UUID node) {
        budgets.remove(node);
        packageSteps.remove(node);
        for (Job job : jobs.values()) {
            if (node.equals(job.target.device) && (job.target.player == null || job.draft != null)
                    || job.pinned && job.route.subList(job.stage, job.route.size()).contains(node)) {
                release(job);
                job.returning = true;
            }
        }
    }

    List<NetworkNode> route(Endpoint from, Endpoint to, ServerLevel level) {
        List<NetworkNode> ground = route(from, to, level, false);
        boolean freeRelay = ground.stream().skip(1).limit(Math.max(0, ground.size() - 2)).allMatch(node -> routerUsed(node) == 0);
        if ((ground.isEmpty() || !freeRelay) && canUseAircraft(from, to, level)) {
            var air = route(from, to, level, true);
            if (!air.isEmpty() && (ground.isEmpty() || pathCost(air) < pathCost(ground))) {
                return air;
            }
        }
        return ground;
    }

    private long pathCost(List<NetworkNode> path) {
        if (path.size() < 2) {
            return 0;
        }
        return 2L * path.stream().mapToInt(this::routerUsed).sum() - routerUsed(path.getFirst()) - routerUsed(path.getLast());
    }

    boolean connected(Endpoint from, Endpoint to, ServerLevel level) {
        var sender = world.node(from.device);
        var receiver = world.node(to.device);
        UUID actor = actor(from, to, sender);
        return connected(from, sender, to, receiver, level, actor, false)
                || canUseAircraft(from, to, level) && connected(from, sender, to, receiver, level, actor, true);
    }

    boolean canRead(Endpoint terminal, NetworkRecord server, ServerLevel level) {
        if (!server.settings().accessible(terminal.player)) {
            return false;
        }
        var remote = Endpoint.node(server);
        var device = world.node(terminal.device);
        return readablePath(terminal, device, remote, server, level, false)
                || canUseAircraft(terminal, remote, level) && readablePath(terminal, device, remote, server, level, true);
    }

    private boolean readablePath(Endpoint terminal, NetworkNode device, Endpoint remote, NetworkRecord server,
                                 ServerLevel level, boolean aircraft) {
        return Routes.allowed(world, server, aircraft)
                && findRouters(terminal, device, remote, server, level, terminal.player, aircraft) != null;
    }

    private boolean canUseAircraft(Endpoint from, Endpoint to, ServerLevel level) {
        if (world.hasMovingNodes()) {
            return true;
        }
        UUID player = from.player != null ? from.player : to.player;
        ServerPlayer user = player == null ? null : level.getServer().getPlayerList().getPlayer(player);
        return user != null && WorldPositions.inSubLevel(user.level(), user.position());
    }

    List<NetworkNode> route(Endpoint from, Endpoint to, ServerLevel level, boolean aircraft) {
        NetworkNode sender = world.node(from.device);
        NetworkNode receiver = world.node(to.device);
        UUID actor = actor(from, to, sender);
        if (!validEndpoints(from, sender, to, receiver, actor, aircraft)) {
            return List.of();
        }
        var pair = findRouters(from, sender, to, receiver, level, actor, aircraft);
        return pair == null ? List.of() : Routes.path(world, pair.source(), pair.target(), actor, aircraft);
    }

    private static UUID actor(Endpoint from, Endpoint to, NetworkNode sender) {
        if (from.player != null || to.player != null) {
            return from.player != null ? from.player : to.player;
        }
        return sender == null ? null : sender.settings().owner;
    }

    private boolean connected(Endpoint from, NetworkNode sender, Endpoint to, NetworkNode receiver,
                              ServerLevel level, UUID actor, boolean aircraft) {
        return validEndpoints(from, sender, to, receiver, actor, aircraft)
                && findRouters(from, sender, to, receiver, level, actor, aircraft) != null;
    }

    private boolean validEndpoints(Endpoint from, NetworkNode sender, Endpoint to, NetworkNode receiver,
                                   UUID actor, boolean aircraft) {
        if (from.player == null && (sender == null || !sender.online())
                || to.player == null && (receiver == null || !receiver.online())
                || sender != null && !Routes.allowed(world, sender, aircraft)
                || receiver != null && !Routes.allowed(world, receiver, aircraft)) {
            return false;
        }
        return canAccessServer(sender, actor) && canAccessServer(receiver, actor);
    }

    private record RouterPair(NetworkNode source, NetworkNode target) {}

    private RouterPair findRouters(Endpoint from, NetworkNode sender, Endpoint to, NetworkNode receiver,
                                   ServerLevel level, UUID actor, boolean aircraft) {
        List<NetworkNode> targets = routers(to, receiver, level, actor, aircraft);
        if (targets.isEmpty()) {
            return null;
        }
        var topology = world.routing(aircraft);
        for (NetworkNode source : routers(from, sender, level, actor, aircraft)) {
            for (NetworkNode target : targets) {
                if (topology.connected(source, target)) {
                    return new RouterPair(source, target);
                }
            }
        }
        return null;
    }

    private List<NetworkNode> routers(Endpoint endpoint, NetworkNode node, ServerLevel level, UUID actor, boolean aircraft) {
        if (isTicker(node)) {
            return Routes.tickerRouters(world, node, aircraft).stream()
                    .filter(router -> router.settings().accessible(actor))
                    .toList();
        }
        NetworkNode router = router(endpoint, node, level, aircraft);
        return Routes.canUse(router, actor) ? List.of(router) : List.of();
    }

    private static boolean isTicker(NetworkNode node) {
        return node != null && node.type().family == DeviceType.Family.TICKER;
    }

    private static boolean canAccessServer(NetworkNode machine, UUID actor) {
        return machine == null || machine.type().family != DeviceType.Family.SERVER || machine.settings().accessible(actor);
    }

    private NetworkNode router(Endpoint endpoint, NetworkNode node, ServerLevel level, boolean aircraft) {
        if (endpoint.player != null) {
            NetworkNode router = world.node(endpoint.router);
            if (router == null || !Routes.allowed(world, router, aircraft)) {
                return null;
            }
            if (node != null && node.type().family == DeviceType.Family.TERMINAL) {
                return Routes.allowed(world, node, aircraft)
                        && Routes.covers(world, router, node.level(), world.position(node), aircraft) ? router : null;
            }
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(endpoint.player);
            if (player == null || !aircraft && WorldPositions.inSubLevel(player.level(), player.position())) {
                return null;
            }
            var point = aircraft ? WorldPositions.project(player.level(), player.position()) : player.position();
            return Routes.covers(world, router, player.serverLevel(), point, aircraft) ? router : null;
        }
        if (node == null) {
            return null;
        }
        return node.type().family == DeviceType.Family.ROUTER ? Routes.allowed(world, node, aircraft) ? node : null
                : Routes.access(world, node, aircraft);
    }

    static boolean immediateItems(List<NetworkNode> path, ItemStack item, int amount) {
        return !path.isEmpty() && item.isStackable() && amount > 0 && amount < NetworkMenu.INSTANT_ITEM_LIMIT;
    }

    static int itemSlotLimit(ItemStack item) { return item.getMaxStackSize() * 9; }

    private Budget budget(NetworkNode node, long now) {
        Budget budget = budgets.computeIfAbsent(node.id(), ignored -> new Budget());
        budget.refresh(now, node.rate());
        if (!node.online()) {
            budget.remaining = 0;
        }
        return budget;
    }

    void tick(ServerLevel level, long now) {
        var iterator = jobs.values().iterator();
        while (iterator.hasNext()) {
            Job job = iterator.next();
            if (advance(job, level, now)) {
                release(job);
                iterator.remove();
                world.setDirty();
            }
        }
        if (now % 200 == 0) {
            budgets.entrySet().removeIf(entry -> entry.getValue().time < now - 200);
            packageSteps.entrySet().removeIf(entry -> entry.getValue() < now - 200);
        }
        if (now % 20 == 0 && (!recovery.isEmpty() || !fluidRecovery.isEmpty())) {
            for (var player : level.getServer().getPlayerList().getPlayers()) {
                claim(player);
                if (fluidRecovery.containsKey(player.getUUID())) {
                    claimInventoryFluid(player);
                }
            }
        }
    }

    private boolean advance(Job job, ServerLevel level, long now) {
        if (job.returning || job.waited >= 6000) {
            return world.frozenServer(job.source.device) == null && returnToSource(job, level);
        }
        if (job.kind == Kind.PACKAGE && world.node(job.target.device) instanceof PassiveNode ticker
                && isTicker(ticker) && !ticker.tickerAddress().matches(job.item)) {
            return returnToSource(job, level);
        }
        if (!job.pinned) {
            if (world.frozenServer(job.source.device) != null || world.frozenServer(job.target.device) != null) {
                return false;
            }
            var oldPath = route(job.source, job.target, level);
            if (oldPath.isEmpty()) {
                waitFor(job);
                return false;
            }
            pin(job, oldPath);
            world.setDirty();
            return false;
        }
        var current = world.node(job.route.get(job.stage));
        if (current == null || !current.online()) {
            return false;
        }
        if (!job.admitted) {
            int slot = availableSlot(job, current);
            if (slot >= 0) {
                occupy(job, slot);
                world.setDirty();
            }
            return false;
        }
        boolean parcel = job.kind == Kind.PACKAGE;
        if (parcel && packageSteps.getOrDefault(current.id(), Long.MIN_VALUE) == now) {
            return false;
        }
        double units = job.units();
        if (job.work + 1e-8 < units) {
            var budget = budget(current, now);
            double amount = Math.min(Math.min(units - job.work, budget.remaining), current.rate() / current.type().capacity);
            if (amount <= 1e-8) {
                return false;
            }
            budget.remaining -= amount;
            job.work += amount;
            if (parcel) {
                packageSteps.put(current.id(), now);
            }
            world.setDirty();
        }
        if (job.work + 1e-8 < units) {
            return false;
        }
        if (job.stage + 1 < job.route.size()) {
            UUID nextId = job.route.get(job.stage + 1);
            NetworkNode next = world.node(nextId);
            if (next != null && next.online() && (world.routing(false).adjacent(current.id(), nextId)
                    || world.hasMovingNodes() && world.routing(true).adjacent(current.id(), nextId))) {
                int slot = availableSlot(job, next);
                if (slot >= 0) {
                    release(job);
                    job.stage++;
                    job.work = 0;
                    occupy(job, slot);
                    if (parcel) {
                        packageSteps.put(current.id(), now);
                    }
                    world.setDirty();
                }
            }
            return false;
        }
        if (world.frozenServer(job.target.device) != null) {
            return false;
        }
        boolean delivered = deliver(job, level);
        if (!delivered) {
            if (job.kind != Kind.ITEMS || job.cursorMenu == null) {
                waitFor(job);
            }
        } else if (parcel) {
            packageSteps.put(current.id(), now);
        } else if (!job.returning && job.responsible != null && job.kind != Kind.PACKAGE) {
            (job.target.player == null ? lastSent : lastReceived).put(job.responsible, now);
        }
        return delivered;
    }

    private void claimInventoryFluid(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().items.size() && fluidRecovery.containsKey(player.getUUID()); i++) {
            var original = player.getInventory().getItem(i);
            var filled = claimFluid(player, original);
            if (!ItemStack.matches(original, filled)) {
                player.getInventory().setItem(i, filled);
            }
        }
    }

    private void waitFor(Job job) {
        job.waited++;
        if (job.waited % 20 == 1) {
            world.setDirty();
        }
    }

    private boolean deliver(Job job, ServerLevel level) {
        NetworkNode target = world.node(job.target.device);
        if (job.target.player != null) {
            if (job.draft != null) {
                var grid = world.draft(job.draft, job.target.player);
                ItemStack existing = grid.getItem(job.draftSlot);
                if (existing.isEmpty()) {
                    grid.setItem(job.draftSlot, job.item);
                    job.item = ItemStack.EMPTY;
                    return true;
                }
                if (ItemStack.isSameItemSameComponents(existing, job.item)
                        && existing.getCount() + job.item.getCount() <= existing.getMaxStackSize()) {
                    grid.setItem(job.draftSlot, existing.copyWithCount(existing.getCount() + job.item.getCount()));
                    job.item = ItemStack.EMPTY;
                    return true;
                }
                return false;
            }
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(job.target.player);
            if (player == null || job.kind == Kind.PACKAGE || job.item.isEmpty()) {
                return false;
            }
            if (job.cursorMenu != null) {
                if (player.containerMenu == job.cursorMenu && job.cursorMenu.stillValid(player)) {
                    if (job.kind == Kind.ITEMS) {
                        if (!job.cursorMenu.receiveItemOnCursor(job.item, NetworkMenu.ROW)) {
                            return false;
                        }
                        job.item = ItemStack.EMPTY;
                        return true;
                    }
                    if (job.cursorMenu.receiveFluidOnCursor(job.item)) {
                        job.item = ItemStack.EMPTY;
                        return true;
                    }
                } else {
                    job.cursorMenu = null;
                }
            }
            if (job.kind == Kind.FLUIDS && CraftingPlanner.inventorySpace(player, job.item) == 0) {
                return false;
            }
            player.getInventory().add(job.item);
            return job.item.isEmpty();
        }
        if (job.kind == Kind.PACKAGE) {
            if (!(target instanceof PassiveNode ticker) || !isTicker(ticker)) {
                return false;
            }
            boolean accepted = TickerPackages.accept(ticker, job.item);
            if (accepted) {
                job.item = ItemStack.EMPTY;
            }
            return accepted;
        }
        if (job.kind == Kind.FLUIDS) {
            job.fluid.shrink(world.storage.fill(target, job.fluid, FluidAction.EXECUTE));
            if (job.fluid.isEmpty() && !job.item.isEmpty()) {
                giveOrRecover(level, job.responsible, job.item);
            }
            return job.fluid.isEmpty();
        }
        job.item = world.storage.insert(target, job.item, false);
        return job.item.isEmpty();
    }

    private boolean returnToSource(Job job, ServerLevel level) {
        NetworkNode sender = world.node(job.source.device);
        if (job.kind == Kind.PACKAGE && PackageItem.isPackage(job.item)) {
            if (sender instanceof PassiveNode ticker && isTicker(ticker)) {
                job.item = ItemHandlerHelper.insertItem(ticker.tickerInventory(), job.item, false);
            }
        }
        if (job.kind == Kind.FLUIDS) {
            if (job.source.player != null && !job.item.isEmpty()) {
                var container = job.item.getCapability(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.ITEM);
                if (container != null) {
                    job.fluid.shrink(container.fill(job.fluid, FluidAction.EXECUTE));
                    job.item = container.getContainer();
                }
                giveOrRecover(level, job.responsible, job.item);
            } else if (!job.originalContainer.isEmpty() && !job.generatedContainer) {
                ItemStack returned = job.returnBucketToServer ? world.storage.restoreItems(sender, job.originalContainer)
                        : job.originalContainer;
                giveOrRecover(level, job.responsible, returned);
            }
            if (!job.generatedStock) {
                if (sender != null && sender.type().family == DeviceType.Family.SERVER) {
                    job.fluid.shrink(world.storage.restoreFluid(sender, job.fluid));
                }
                recoverFluid(job.responsible, job.fluid);
            }
            return true;
        }
        if (job.generatedStock) {
            return true;
        }
        if (job.source.player != null) {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(job.source.player);
            if (player != null) {
                player.getInventory().add(job.item);
            }
        } else if (job.kind == Kind.ITEMS && sender != null && sender.type().family == DeviceType.Family.SERVER) {
            job.item = world.storage.restoreItems(sender, job.item);
        }
        recover(job.responsible, job.item);
        return true;
    }

    private void giveOrRecover(ServerLevel level, UUID owner, ItemStack stack) {
        ServerPlayer player = owner == null ? null : level.getServer().getPlayerList().getPlayer(owner);
        if (player != null) {
            player.getInventory().add(stack);
        }
        recover(owner, stack);
    }

    void load(CompoundTag root, HolderLookup.Provider access) {
        for (Tag raw : root.getList("Transfers", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            Kind kind;
            try {
                kind = Kind.valueOf(entry.getString("Kind"));
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            var job = new Job(kind, Endpoint.load(entry.getCompound("Source")), Endpoint.load(entry.getCompound("Target")),
                    NetworkNode.Settings.uuid(entry, "Owner"), ItemStack.parseOptional(access, entry.getCompound("Item")),
                    FluidStack.parseOptional(access, entry.getCompound("Fluid")), entry.getLong("Created"));
            if (kind == Kind.FLUIDS ? job.fluid.isEmpty() : job.item.isEmpty()) {
                continue;
            }
            job.waited = entry.getInt("Waited");
            job.returning = entry.getBoolean("Returning");
            job.admitted = entry.getBoolean("Admitted");
            job.pinned = entry.getBoolean("Pinned");
            job.blockedRouter = NetworkNode.Settings.uuid(entry, "BlockedRouter");
            job.returnBucketToServer = entry.getBoolean("ReturnBucketToServer");
            job.generatedStock = entry.getBoolean("GeneratedStock");
            job.generatedContainer = entry.getBoolean("GeneratedContainer");
            job.originalContainer = ItemStack.parseOptional(access, entry.getCompound("OriginalContainer"));
            job.draft = NetworkNode.Settings.uuid(entry, "Draft");
            job.draftSlot = Math.clamp(entry.getInt("DraftSlot"), 0, 8);
            job.route = entry.getList("Route", Tag.TAG_INT_ARRAY).stream().map(net.minecraft.nbt.NbtUtils::loadUUID).toList();
            job.stage = Math.clamp(entry.getInt("Stage"), 0, job.route.size());
            job.work = Math.clamp(entry.getDouble("Work"), 0, job.units());
            if (entry.hasUUID("Id")) {
                job.id = entry.getUUID("Id");
            }
            if (job.pinned && job.stage >= job.route.size()) {
                job.pinned = false;
            }
            if (job.pinned && job.admitted && !job.returning && entry.contains("BufferSlot")) {
                occupy(job, entry.getInt("BufferSlot"));
            } else {
                job.admitted = false;
            }
            jobs.put(job.id, job);
        }
        for (Tag raw : root.getList("Recovery", Tag.TAG_COMPOUND)) {
            CompoundTag tag = (CompoundTag) raw;
            if (tag.hasUUID("Owner")) {
                UUID owner = tag.getUUID("Owner");
                if (tag.contains("Item", Tag.TAG_COMPOUND)) {
                    ItemStack.parse(access, tag.getCompound("Item")).ifPresent(stack -> {
                        int count = tag.getInt("ItemCount");
                        recovery.computeIfAbsent(owner, ignored -> new ArrayList<>())
                                .add(count > 0 ? stack.copyWithCount(count) : stack);
                    });
                }
                if (tag.contains("Fluid", Tag.TAG_COMPOUND)) {
                    FluidStack.parse(access, tag.getCompound("Fluid")).ifPresent(stack ->
                            fluidRecovery.computeIfAbsent(owner, ignored -> new ArrayList<>()).add(stack));
                }
            }
        }
    }

    void save(CompoundTag root, HolderLookup.Provider access) {
        var entries = new ListTag();
        jobs.forEach((id, job) -> {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("Id", id);
            tag.putString("Kind", job.kind.name());
            tag.put("Source", job.source.save());
            tag.put("Target", job.target.save());
            NetworkNode.Settings.put(tag, "Owner", job.responsible);
            tag.putLong("Created", job.created);
            tag.putInt("Waited", job.waited);
            tag.putBoolean("Returning", job.returning);
            tag.putBoolean("ReturnBucketToServer", job.returnBucketToServer);
            if (job.generatedStock) {
                tag.putBoolean("GeneratedStock", true);
            }
            if (job.generatedContainer) {
                tag.putBoolean("GeneratedContainer", true);
            }
            tag.put("Item", job.item.saveOptional(access));
            tag.put("Fluid", job.fluid.saveOptional(access));
            tag.put("OriginalContainer", job.originalContainer.saveOptional(access));
            NetworkNode.Settings.put(tag, "Draft", job.draft);
            tag.putInt("DraftSlot", job.draftSlot);
            ListTag route = new ListTag();
            job.route.forEach(node -> route.add(net.minecraft.nbt.NbtUtils.createUUID(node)));
            tag.put("Route", route);
            tag.putInt("Stage", job.stage);
            tag.putDouble("Work", job.work);
            tag.putBoolean("Admitted", job.admitted);
            tag.putBoolean("Pinned", job.pinned);
            tag.putInt("BufferSlot", job.bufferSlot);
            NetworkNode.Settings.put(tag, "BlockedRouter", job.blockedRouter);
            entries.add(tag);
        });
        root.put("Transfers", entries);
        var recovered = new ListTag();
        recovery.forEach((owner, items) -> {
            for (ItemStack item : items) {
                CompoundTag entry = new CompoundTag();
                entry.putUUID("Owner", owner);
                // ItemStack's tag codec accepts only counts up to 99.
                if (item.getCount() > 99) {
                    entry.putInt("ItemCount", item.getCount());
                    entry.put("Item", item.copyWithCount(1).save(access));
                } else {
                    entry.put("Item", item.save(access));
                }
                recovered.add(entry);
            }
        });
        fluidRecovery.forEach((owner, fluids) -> {
            for (FluidStack fluid : fluids) {
                CompoundTag entry = new CompoundTag();
                entry.putUUID("Owner", owner);
                entry.put("Fluid", fluid.save(access));
                recovered.add(entry);
            }
        });
        root.put("Recovery", recovered);
    }
}
