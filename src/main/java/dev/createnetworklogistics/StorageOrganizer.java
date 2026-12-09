package dev.createnetworklogistics;

import com.mojang.logging.LogUtils;
import com.simibubi.create.content.fluids.tank.BoilerData.BoilerFluidHandler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;

final class StorageOrganizer {
    enum Result { ORGANIZED, PARTIAL, UNCHANGED, NO_LAYOUT, RECOVERED, UNVERIFIED }

    private record StackOps<T, K>(ToIntFunction<T> amount, BiFunction<T, Integer, T> copy,
                                  Function<T, K> key) {}
    private static final StackOps<ItemStack, StorageNetwork.StackKey> ITEMS = new StackOps<>(
            ItemStack::getCount, ItemStack::copyWithCount, StorageNetwork.StackKey::new);
    private static final StackOps<FluidStack, StorageNetwork.FluidKey> FLUIDS = new StackOps<>(
            FluidStack::getAmount, FluidStack::copyWithAmount, StorageNetwork.FluidKey::new);

    private record SharedCapacity(int amount) {}
    private record Slot<T>(T original, int limit, ToIntFunction<T> capacity, SharedCapacity shared) {}
    // Item handlers can address a specific slot. For fluids, the handler selects which tank to fill or drain.
    private record Port<T>(List<Slot<T>> slots, Supplier<List<T>> read,
                           BiFunction<T, Boolean, T> extract, BiFunction<T, Boolean, Integer> insert) {}
    private record Destination<T>(Port<T> port, Slot<T> slot) {}
    private record Withdrawal<T>(Port<T> origin, Held<T> stock, long amount) {}
    private record Move(int amount, boolean verified) {}

    private static final class Held<T> {
        final T sample;
        long planned;
        long amount;

        Held(T sample) {
            this.sample = sample;
        }
    }

    static Result organize(List<StorageNetwork.Items> items, List<StorageNetwork.FluidSource> fluids,
                           Consumer<ItemStack> recoverItem, Consumer<FluidStack> recoverFluid) {
        var itemStock = new Stock<>(ITEMS, recoverItem);
        var fluidStock = new Stock<>(FLUIDS, recoverFluid);
        boolean extracted = false;
        boolean recovered;
        boolean conserved;
        boolean skipped = false;
        try {
            skipped = collectItems(items, itemStock) | collectFluids(fluids, fluidStock);
            if (!itemStock.plan() || !fluidStock.plan()) {
                return Result.NO_LAYOUT;
            }
            if (itemStock.changes.isEmpty() && fluidStock.changes.isEmpty()) {
                return skipped ? Result.PARTIAL : Result.UNCHANGED;
            }
            extracted = itemStock.extract() && fluidStock.extract();
            if (extracted) {
                itemStock.refill();
                fluidStock.refill();
                skipped |= itemStock.hasRemainder() || fluidStock.hasRemainder();
            }
        } catch (RuntimeException | LinkageError error) {
            LogUtils.getLogger().warn("Could not organize network storage", error);
            extracted = false;
        } finally {
            try {
                itemStock.restoreOrigins();
            } finally {
                try {
                    fluidStock.restoreOrigins();
                } finally {
                    try {
                        conserved = itemStock.conserved() & fluidStock.conserved();
                    } finally {
                        recovered = itemStock.recoverRemaining() | fluidStock.recoverRemaining();
                    }
                }
            }
        }
        if (!conserved) {
            return Result.UNVERIFIED;
        }
        if (recovered) {
            return Result.RECOVERED;
        }
        if (!extracted) {
            return Result.NO_LAYOUT;
        }
        return skipped || itemStock.unverified || fluidStock.unverified ? Result.PARTIAL : Result.ORGANIZED;
    }

    private static boolean collectItems(List<StorageNetwork.Items> handlers,
                                        Stock<ItemStack, StorageNetwork.StackKey> stock) {
        var virtual = new HashSet<StorageNetwork.StackKey>();
        for (var handler : handlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                var sample = handler.getStackInSlot(slot);
                if (!sample.isEmpty() && handler.infinite(slot)) {
                    virtual.add(new StorageNetwork.StackKey(sample.copyWithCount(1)));
                }
            }
        }
        boolean skipped = false;
        for (var handler : handlers) {
            for (int index = 0; index < handler.getSlots(); index++) {
                int limit = handler.getSlotLimit(index);
                if (handler.infinite(index) || limit <= 0) {
                    continue;
                }
                int slot = index;
                ItemStack original = handler.inventory().getStackInSlot(slot).copy();
                if (virtual.contains(new StorageNetwork.StackKey(original))) {
                    continue;
                }
                if (!original.isEmpty() && (!handler.isItemValid(slot, original)
                        || !ItemStack.isSameItemSameComponents(original, handler.extractItem(slot, original.getCount(), true)))) {
                    skipped = true;
                    continue;
                }
                var plannedSlot = new Slot<>(original, limit, item -> {
                    if (virtual.contains(new StorageNetwork.StackKey(item)) || !handler.isItemValid(slot, item)) {
                        return 0;
                    }
                    if (!original.isEmpty() && !ItemStack.isSameItemSameComponents(original, item)) {
                        // With an occupied slot we can only estimate another item's eventual empty-slot limit.
                        return Math.min(limit, item.getMaxStackSize());
                    }
                    int inserted = limit - handler.insertItem(slot, item.copyWithCount(limit), true).getCount();
                    return (int) Math.min(limit, (long) original.getCount() + inserted);
                }, null);
                stock.ports.add(new Port<>(List.of(plannedSlot), () -> List.of(handler.inventory().getStackInSlot(slot)),
                        (item, simulate) -> handler.extractItem(slot, item.getCount(), simulate),
                        (item, simulate) -> {
                            int offered = item.getCount();
                            return offered - handler.insertItem(slot, item, simulate).getCount();
                        }));
            }
        }
        return skipped;
    }

    private static boolean collectFluids(List<StorageNetwork.FluidSource> sources,
                                         Stock<FluidStack, StorageNetwork.FluidKey> stock) {
        var virtual = new HashSet<StorageNetwork.FluidKey>();
        for (var source : sources) {
            for (int tank = 0; tank < source.handler().getTanks(); tank++) {
                var sample = source.contents(tank);
                if (!sample.isEmpty() && source.infinite(tank, sample)) {
                    virtual.add(new StorageNetwork.FluidKey(sample.copyWithAmount(1)));
                }
            }
        }
        boolean skipped = false;
        for (var source : sources) {
            var handler = source.handler();
            if (source.pulley() != null || handler instanceof BoilerFluidHandler) {
                skipped = true;
                continue;
            }
            if (source.fillsUntilInfinite()) {
                // Priming fluid cannot be drained again and must stay outside the organizer's reversible moves.
                FluidStack stored = handler.getTanks() == 0 ? FluidStack.EMPTY : handler.getFluidInTank(0);
                skipped |= !stored.isEmpty() && !source.infinite(0, stored);
                continue;
            }
            var sharedTank = FluidLogisticsSupport.sharedTank(handler);
            SharedCapacity shared = sharedTank == null ? null : new SharedCapacity(sharedTank.getCapacity());
            List<Slot<FluidStack>> slots = new ArrayList<>();
            boolean inaccessible = false;
            boolean infinite = false;
            for (int index = 0; index < handler.getTanks(); index++) {
                int tank = index;
                FluidStack original = handler.getFluidInTank(tank).copy();
                if (source.infinite(tank, original)) {
                    infinite = true;
                    continue;
                }
                if (virtual.contains(new StorageNetwork.FluidKey(original))) {
                    inaccessible = true;
                    continue;
                }
                if (!original.isEmpty() && (!handler.isFluidValid(tank, original)
                        || !FluidStack.isSameFluidSameComponents(original, handler.drain(original.copy(), FluidAction.SIMULATE)))) {
                    inaccessible = true;
                }
                int limit = handler.getTankCapacity(tank);
                slots.add(new Slot<>(original, limit, fluid -> !virtual.contains(new StorageNetwork.FluidKey(fluid))
                        && handler.isFluidValid(tank, fluid) ? limit : 0, shared));
            }
            // The standard drain operation chooses its own tank. Do not route it through an infinite supply.
            if (slots.isEmpty() || infinite || inaccessible) {
                skipped |= inaccessible || infinite && !slots.isEmpty();
                continue;
            }
            stock.ports.add(new Port<>(slots, () -> {
                List<FluidStack> contents = new ArrayList<>(handler.getTanks());
                for (int tank = 0; tank < handler.getTanks(); tank++) {
                    contents.add(handler.getFluidInTank(tank));
                }
                return contents;
            }, (fluid, simulate) -> handler.drain(fluid, simulate ? FluidAction.SIMULATE : FluidAction.EXECUTE),
                    (fluid, simulate) -> handler.fill(fluid, simulate ? FluidAction.SIMULATE : FluidAction.EXECUTE)));
        }
        return skipped;
    }

    private static final class Stock<T, K> {
        private final StackOps<T, K> ops;
        private final Consumer<T> recovery;
        private final List<Port<T>> ports = new ArrayList<>();
        private final Map<K, Held<T>> held = new LinkedHashMap<>();
        private final Map<Port<T>, Map<K, Long>> original = new LinkedHashMap<>();
        private final Map<Port<T>, Map<K, Long>> changes = new LinkedHashMap<>();
        private final List<Withdrawal<T>> withdrawals = new ArrayList<>();
        private boolean unverified;

        Stock(StackOps<T, K> ops, Consumer<T> recovery) {
            this.ops = ops;
            this.recovery = recovery;
        }

        boolean plan() {
            List<Destination<T>> destinations = new ArrayList<>();
            for (Port<T> port : ports) {
                List<T> stacks = port.slots.stream().map(Slot::original).toList();
                original.put(port, totals(stacks));
                for (Slot<T> slot : port.slots) {
                    destinations.add(new Destination<>(port, slot));
                    int amount = ops.amount.applyAsInt(slot.original);
                    if (amount > 0) {
                        Held<T> stock = held.computeIfAbsent(ops.key.apply(slot.original),
                                unused -> new Held<>(ops.copy.apply(slot.original, 1)));
                        stock.planned += amount;
                    }
                }
            }
            destinations.sort(Comparator.comparingInt((Destination<T> destination) -> destination.slot.limit).reversed());
            var variants = new ArrayList<>(held.entrySet());
            variants.sort(Comparator.comparingLong((Map.Entry<K, Held<T>> entry) -> entry.getValue().planned).reversed());
            var layout = allocate(destinations, variants);
            if (layout == null) {
                var choices = new IdentityHashMap<Held<T>, Long>();
                for (Held<T> stock : held.values()) {
                    choices.put(stock, destinations.stream()
                            .filter(destination -> destination.slot.capacity.applyAsInt(stock.sample) > 0).count());
                }
                variants.sort(Comparator.comparingLong(entry -> choices.get(entry.getValue())));
                layout = allocate(destinations, variants);
                if (layout == null) {
                    return false;
                }
            }
            for (Port<T> port : ports) {
                Map<K, Long> target = layout.getOrDefault(port, Map.of());
                if (!original.get(port).equals(target)) {
                    changes.put(port, target);
                }
            }
            return true;
        }

        private Map<Port<T>, Map<K, Long>> allocate(List<Destination<T>> destinations,
                                                    List<Map.Entry<K, Held<T>>> variants) {
            var free = new LinkedList<>(destinations);
            var shared = new IdentityHashMap<SharedCapacity, Integer>();
            Map<Port<T>, Map<K, Long>> layout = new LinkedHashMap<>();
            for (var entry : variants) {
                Held<T> stock = entry.getValue();
                long remaining = stock.planned;
                var positions = free.listIterator();
                while (remaining > 0 && positions.hasNext()) {
                    var destination = positions.next();
                    Slot<T> slot = destination.slot;
                    int limit = slot.capacity.applyAsInt(stock.sample);
                    if (slot.shared != null) {
                        limit = Math.min(limit, shared.getOrDefault(slot.shared, slot.shared.amount));
                    }
                    int amount = (int) Math.min(limit, remaining);
                    if (amount <= 0) {
                        continue;
                    }
                    layout.computeIfAbsent(destination.port, unused -> new LinkedHashMap<>())
                            .merge(entry.getKey(), (long) amount, Long::sum);
                    remaining -= amount;
                    positions.remove();
                    if (slot.shared != null) {
                        shared.put(slot.shared, shared.getOrDefault(slot.shared, slot.shared.amount) - amount);
                    }
                }
                if (remaining > 0) {
                    return null;
                }
            }
            return layout;
        }

        boolean extract() {
            for (var change : changes.entrySet()) {
                Port<T> port = change.getKey();
                Map<K, Long> snapshot = original.get(port);
                if (!totals(port.read.get()).equals(snapshot)) {
                    return false;
                }
                for (var entry : snapshot.entrySet()) {
                    if (!Objects.equals(entry.getValue(), change.getValue().get(entry.getKey()))
                            && !extract(port, entry.getKey(), entry.getValue())) {
                        return false;
                    }
                }
            }
            return true;
        }

        private boolean extract(Port<T> port, K key, long originalAmount) {
            Held<T> stock = held.get(key);
            long remaining = originalAmount;
            try {
                while (remaining > 0) {
                    int requested = (int) Math.min(remaining, Integer.MAX_VALUE);
                    Move move = measure(port, key, requested, false, () -> {
                        T taken = port.extract.apply(ops.copy.apply(stock.sample, requested), false);
                        int amount = ops.amount.applyAsInt(taken);
                        return amount > 0 && key.equals(ops.key.apply(taken)) ? amount : 0;
                    });
                    remaining -= move.amount;
                    stock.amount += move.amount;
                    if (!move.verified || move.amount == 0) {
                        return false;
                    }
                }
                return true;
            } finally {
                if (remaining < originalAmount) {
                    withdrawals.add(new Withdrawal<>(port, stock, originalAmount - remaining));
                }
            }
        }

        void refill() {
            for (var change : changes.entrySet()) {
                Port<T> port = change.getKey();
                for (var entry : change.getValue().entrySet()) {
                    if (!Objects.equals(entry.getValue(), original.get(port).get(entry.getKey()))) {
                        deposit(port, held.get(entry.getKey()), entry.getValue());
                    }
                }
            }
        }

        void restoreOrigins() {
            for (Withdrawal<T> withdrawal : withdrawals.reversed()) {
                if (withdrawal.stock.amount > 0) {
                    try {
                        deposit(withdrawal.origin, withdrawal.stock, withdrawal.amount);
                    } catch (RuntimeException | LinkageError error) {
                        LogUtils.getLogger().warn("Could not return organized stock to its original storage", error);
                    }
                }
            }
        }

        private void deposit(Port<T> port, Held<T> stock, long maximum) {
            K key = ops.key.apply(stock.sample);
            long remaining = Math.min(maximum, stock.amount);
            while (remaining > 0) {
                int offered = (int) Math.min(remaining, Integer.MAX_VALUE);
                int simulated = port.insert.apply(ops.copy.apply(stock.sample, offered), true);
                int requested = Math.clamp(simulated, 0, offered);
                if (requested == 0) {
                    break;
                }
                Move move = measure(port, key, requested, true,
                        () -> port.insert.apply(ops.copy.apply(stock.sample, requested), false));
                stock.amount -= move.amount;
                remaining -= move.amount;
                if (!move.verified || move.amount == 0) {
                    unverified |= !move.verified;
                    break;
                }
            }
        }

        private Move measure(Port<T> port, K key, int requested, boolean inserting, IntSupplier transfer) {
            long before = amountIn(port, key);
            int reported = 0;
            boolean completed = false;
            try {
                reported = transfer.getAsInt();
                completed = true;
            } catch (RuntimeException | LinkageError error) {
                LogUtils.getLogger().warn("A storage handler failed during organization", error);
            }
            try {
                long after = amountIn(port, key);
                long observed = inserting ? after - before : before - after;
                // A voiding handler can report acceptance without storing anything.
                int moved = (int) Math.clamp(observed, 0L, (long) requested);
                return new Move(moved, completed && observed == reported && moved == reported);
            } catch (RuntimeException | LinkageError error) {
                LogUtils.getLogger().warn("Could not verify a storage handler after organization", error);
                return new Move(Math.clamp(reported, 0, requested), false);
            }
        }

        private Map<K, Long> totals(List<T> contents) {
            Map<K, Long> result = new LinkedHashMap<>();
            for (T stack : contents) {
                int count = ops.amount.applyAsInt(stack);
                if (count > 0) {
                    result.merge(ops.key.apply(stack), (long) count, Long::sum);
                }
            }
            return result;
        }

        private long amountIn(Port<T> port, K key) {
            long total = 0;
            for (T stack : port.read.get()) {
                int count = ops.amount.applyAsInt(stack);
                if (count > 0 && key.equals(ops.key.apply(stack))) {
                    total += count;
                }
            }
            return total;
        }

        boolean recoverRemaining() {
            boolean recovered = false;
            for (Held<T> stock : held.values()) {
                while (stock.amount > 0) {
                    int count = (int) Math.min(stock.amount, Integer.MAX_VALUE);
                    recovery.accept(ops.copy.apply(stock.sample, count));
                    stock.amount -= count;
                    recovered = true;
                }
            }
            return recovered;
        }

        boolean hasRemainder() {
            return held.values().stream().anyMatch(stock -> stock.amount > 0);
        }

        boolean conserved() {
            if (changes.isEmpty()) {
                return true;
            }
            try {
                Map<K, Long> actual = new LinkedHashMap<>();
                for (Port<T> port : ports) {
                    totals(port.read.get()).forEach((key, amount) -> actual.merge(key, amount, Long::sum));
                }
                var expected = new LinkedHashMap<K, Long>();
                held.forEach((key, stock) -> {
                    expected.put(key, stock.planned);
                    if (stock.amount > 0) {
                        actual.merge(key, stock.amount, Long::sum);
                    }
                });
                if (!expected.equals(actual)) {
                    LogUtils.getLogger().error("Stock in storage and recovery did not match the organization snapshot");
                    return false;
                }
                return true;
            } catch (RuntimeException | LinkageError error) {
                LogUtils.getLogger().warn("Could not check the final stock totals after organization", error);
                return false;
            }
        }
    }

    private StorageOrganizer() {}
}
