package dev.createnetworklogistics;

import com.simibubi.create.content.logistics.packager.InventorySummary;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;

public final class StorageItemAccess implements IItemHandler {
    private record SlotRef(StorageNetwork.Items handler, int slot) {}

    private final Supplier<NetworkNode> source;
    private final Map<StorageNetwork.StackKey, Integer> packaged;
    private final boolean manualPacking;
    private NetworkNode scannedSource;
    private long revision = -1;
    private long time = Long.MIN_VALUE;
    private List<SlotRef> slots = List.of();
    private List<StorageNetwork.Items> inventories = List.of();

    StorageItemAccess(Supplier<NetworkNode> source) {
        this(source, null, false);
    }

    private StorageItemAccess(Supplier<NetworkNode> source, Map<StorageNetwork.StackKey, Integer> packaged,
                              boolean manualPacking) {
        this.source = source;
        this.packaged = packaged;
        this.manualPacking = manualPacking;
    }

    public void addToCreateSummary(InventorySummary summary) {
        NetworkNode server = source.get();
        if (server == null || !server.online()) {
            return;
        }
        for (StorageNetwork.Stock stock : NetworkWorld.get(server.level()).storage.stock(server)) {
            summary.add(stock.stack(), StorageNetwork.createStockCount(stock.count(), stock.infinite()));
        }
    }

    public IItemHandler forPacking(boolean manual) {
        return new StorageItemAccess(source, new HashMap<>(), manual);
    }

    public boolean unpack(List<ItemStack> contents, boolean simulate) {
        NetworkNode server = source.get();
        return server != null && NetworkWorld.get(server.level()).storage.unpack(server, contents, simulate);
    }

    private List<SlotRef> slots() {
        NetworkNode server = source.get();
        if (server == null || !(server.entity().getLevel() instanceof ServerLevel level) || !server.online()) {
            scannedSource = null;
            slots = List.of();
            inventories = List.of();
            return slots;
        }
        var world = NetworkWorld.get(level);
        if (server != scannedSource || time != level.getGameTime() || revision != world.storageRevision()) {
            scannedSource = server;
            time = level.getGameTime();
            revision = world.storageRevision();
            var current = new ArrayList<SlotRef>();
            inventories = world.storage.itemHandlers(server);
            var ordered = StorageNetwork.orderedItemSlots(inventories);
            var infinite = new HashSet<StorageNetwork.StackKey>();
            for (var slot : ordered) {
                if (slot.infinite() && !slot.stack().isEmpty()) {
                    infinite.add(new StorageNetwork.StackKey(slot.stack()));
                }
            }
            for (var slot : ordered) {
                if (!slot.infinite() && infinite.contains(new StorageNetwork.StackKey(slot.stack()))) {
                    continue;
                }
                var ref = new SlotRef(slot.handler(), slot.index());
                current.add(ref);
                if (manualPacking && !slot.stack().isEmpty()) {
                    // Manual Create packing makes one pass through slots and a parcel has nine slots.
                    int slotsNeeded = slot.infinite() ? 9 : 1 + (slot.stack().getCount() - 1) / slot.stack().getMaxStackSize();
                    for (int repeat = 1; repeat < Math.min(9, slotsNeeded); repeat++) {
                        current.add(ref);
                    }
                }
            }
            slots = current;
        }
        return slots;
    }

    private SlotRef ref(int slot) {
        var current = slots();
        return slot >= 0 && slot < current.size() ? current.get(slot) : null;
    }

    @Override public int getSlots() { return slots().size(); }

    @Override
    public ItemStack getStackInSlot(int slot) {
        SlotRef ref = ref(slot);
        return ref == null ? ItemStack.EMPTY : ref.handler.getStackInSlot(ref.slot);
    }

    @Override
    public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
        SlotRef ref = ref(slot);
        if (ref == null) {
            return stack;
        }
        return StorageNetwork.hasInfiniteItem(inventories, stack) ? ItemStack.EMPTY
                : ref.handler.insertItem(ref.slot, stack, simulate);
    }

    @Override
    public ItemStack extractItem(int slot, int amount, boolean simulate) {
        SlotRef ref = ref(slot);
        if (ref == null || amount <= 0) {
            return ItemStack.EMPTY;
        }
        ItemStack sample = ref.handler.getStackInSlot(ref.slot);
        if (sample.isEmpty()) {
            return ItemStack.EMPTY;
        }
        if (!ref.handler.infinite(ref.slot) && !StorageNetwork.hasInfiniteItem(inventories, sample)) {
            return ref.handler.extractItem(ref.slot, amount, simulate);
        }
        int limit = StorageNetwork.extractionLimit(scannedSource.settings().infiniteItemLimit);
        if (packaged == null) {
            return sample.copyWithCount(Math.min(amount, limit));
        }
        var key = new StorageNetwork.StackKey(sample.copyWithCount(1));
        int allowed = Math.min(amount, limit - packaged.getOrDefault(key, 0));
        if (allowed <= 0) {
            return ItemStack.EMPTY;
        }
        if (!simulate) {
            packaged.merge(key, allowed, Integer::sum);
        }
        return sample.copyWithCount(allowed);
    }

    @Override
    public int getSlotLimit(int slot) {
        SlotRef ref = ref(slot);
        return ref == null ? 64 : ref.handler.getSlotLimit(ref.slot);
    }

    @Override
    public boolean isItemValid(int slot, ItemStack stack) {
        SlotRef ref = ref(slot);
        return ref != null && (StorageNetwork.hasInfiniteItem(inventories, stack) || ref.handler.isItemValid(ref.slot, stack));
    }
}
