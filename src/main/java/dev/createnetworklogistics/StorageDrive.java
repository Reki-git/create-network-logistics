package dev.createnetworklogistics;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;

final class StorageDrive extends BlockEntity {
    static final int ITEM_LIMIT = 27_000_000;
    static final int FLUID_LIMIT = 10_000_000;
    static final String DATA = "Drive";

    private ItemStack item = ItemStack.EMPTY;
    private FluidStack fluid = FluidStack.EMPTY;
    private int amount;
    private final IItemHandler items = new IItemHandler() {
        @Override public int getSlots() { return item.isEmpty() ? 0 : 1; }
        @Override public int getSlotLimit(int slot) { return slot == 0 ? ITEM_LIMIT : 0; }
        @Override public ItemStack getStackInSlot(int slot) {
            return slot == 0 && amount > 0 ? item.copyWithCount(amount) : ItemStack.EMPTY;
        }

        @Override public boolean isItemValid(int slot, ItemStack offered) {
            return slot == 0 && !item.isEmpty() && ItemStack.isSameItemSameComponents(item, offered);
        }

        @Override public ItemStack insertItem(int slot, ItemStack offered, boolean simulate) {
            if (!isItemValid(slot, offered)) {
                return offered;
            }
            if (full()) {
                return ItemStack.EMPTY;
            }
            int stored = Math.min(room(), offered.getCount());
            if (!simulate) {
                change(stored);
            }
            return offered.copyWithCount(offered.getCount() - stored);
        }

        @Override public ItemStack extractItem(int slot, int requested, boolean simulate) {
            if (slot != 0 || item.isEmpty()) {
                return ItemStack.EMPTY;
            }
            int removed = Math.clamp(requested, 0, amount);
            if (!simulate && !full()) {
                change(-removed);
            }
            return item.copyWithCount(removed);
        }
    };
    private final IItemHandler automationItems = new IItemHandler() {
        @Override public int getSlots() { return 1; }
        @Override public int getSlotLimit(int slot) { return items.getSlotLimit(slot); }
        @Override public ItemStack getStackInSlot(int slot) { return items.getStackInSlot(slot); }
        @Override public boolean isItemValid(int slot, ItemStack offered) { return items.isItemValid(slot, offered); }

        @Override public ItemStack insertItem(int slot, ItemStack offered, boolean simulate) {
            return automationBlocked() ? offered : items.insertItem(slot, offered, simulate);
        }

        @Override public ItemStack extractItem(int slot, int requested, boolean simulate) {
            return automationBlocked() || item.isEmpty() ? ItemStack.EMPTY
                    : items.extractItem(slot, Math.min(requested, item.getMaxStackSize()), simulate);
        }
    };
    private final IFluidHandler fluids = new IFluidHandler() {
        @Override public int getTanks() { return fluid.isEmpty() ? 0 : 1; }
        @Override public int getTankCapacity(int tank) { return tank == 0 ? FLUID_LIMIT : 0; }
        @Override public FluidStack getFluidInTank(int tank) {
            return tank == 0 && amount > 0 ? fluid.copyWithAmount(amount) : FluidStack.EMPTY;
        }

        @Override public boolean isFluidValid(int tank, FluidStack offered) {
            return tank == 0 && !fluid.isEmpty() && FluidStack.isSameFluidSameComponents(fluid, offered);
        }

        @Override public int fill(FluidStack offered, FluidAction action) {
            if (!isFluidValid(0, offered)) {
                return 0;
            }
            if (full()) {
                return offered.getAmount();
            }
            int stored = Math.min(room(), offered.getAmount());
            if (action.execute()) {
                change(stored);
            }
            return stored;
        }

        @Override public FluidStack drain(FluidStack requested, FluidAction action) {
            return isFluidValid(0, requested) ? drain(requested.getAmount(), action) : FluidStack.EMPTY;
        }

        @Override public FluidStack drain(int requested, FluidAction action) {
            if (fluid.isEmpty() || requested <= 0) {
                return FluidStack.EMPTY;
            }
            if (full()) {
                return fluid.copyWithAmount(requested);
            }
            int removed = Math.min(requested, amount);
            if (action.execute()) {
                change(-removed);
            }
            return fluid.copyWithAmount(removed);
        }
    };
    private final IFluidHandler automationFluids = new IFluidHandler() {
        @Override public int getTanks() { return 1; }
        @Override public int getTankCapacity(int tank) { return fluids.getTankCapacity(tank); }
        @Override public FluidStack getFluidInTank(int tank) { return fluids.getFluidInTank(tank); }
        @Override public boolean isFluidValid(int tank, FluidStack offered) { return fluids.isFluidValid(tank, offered); }

        @Override public int fill(FluidStack offered, FluidAction action) {
            return automationBlocked() ? 0 : fluids.fill(offered, action);
        }

        @Override public FluidStack drain(FluidStack requested, FluidAction action) {
            return automationBlocked() ? FluidStack.EMPTY : fluids.drain(requested, action);
        }

        @Override public FluidStack drain(int requested, FluidAction action) {
            return automationBlocked() ? FluidStack.EMPTY : fluids.drain(requested, action);
        }
    };

    StorageDrive(BlockPos pos, BlockState state) {
        super(NetworkContent.DRIVE_ENTITY.get(), pos, state);
    }

    boolean bound() { return !item.isEmpty() || !fluid.isEmpty(); }
    boolean full() { return bound() && room() == 0; }
    int room() { return !bound() ? 0 : Math.max(0, (fluid.isEmpty() ? ITEM_LIMIT : FLUID_LIMIT) - amount); }
    ItemStack item() { return item.copy(); }
    FluidStack fluid() { return fluid.copy(); }
    IItemHandler items() { return items; }
    IFluidHandler fluids() { return fluids; }
    IItemHandler automationItems(Direction side) { return automationItems; }
    IFluidHandler automationFluids(Direction side) { return automationFluids; }

    private boolean automationBlocked() {
        return isRemoved() || !(level instanceof ServerLevel serverLevel) || NetworkWorld.get(serverLevel).storage.organizing();
    }

    void bind(ItemStack sample, FluidStack liquid) {
        if (amount > 0 || sample.isEmpty() && liquid.isEmpty()) {
            return;
        }
        if (liquid.isEmpty() && sample.getItem() instanceof BucketItem) {
            var container = sample.copyWithCount(1).getCapability(Capabilities.FluidHandler.ITEM);
            if (container != null) {
                liquid = container.getFluidInTank(0);
            }
        }
        item = liquid.isEmpty() ? sample.copyWithCount(1) : ItemStack.EMPTY;
        fluid = liquid.isEmpty() ? FluidStack.EMPTY : liquid.copyWithAmount(1);
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            NetworkWorld.get(serverLevel).invalidateStorage();
            serverLevel.invalidateCapabilities(worldPosition);
        }
    }

    void store(int count) {
        change(Math.clamp(count, 0, room()));
    }

    private void change(int count) {
        if (count != 0) {
            amount += count;
            setChanged();
        }
    }

    CompoundTag contents(HolderLookup.Provider access) {
        var data = new CompoundTag();
        if (!item.isEmpty()) {
            data.put("Item", item.save(access));
        } else if (!fluid.isEmpty()) {
            data.put("Fluid", fluid.save(access));
        }
        data.putInt("Amount", amount);
        return data;
    }

    void readContents(CompoundTag data, HolderLookup.Provider access) {
        fluid = FluidStack.parseOptional(access, data.getCompound("Fluid")).copyWithAmount(1);
        item = fluid.isEmpty() ? ItemStack.parseOptional(access, data.getCompound("Item")).copyWithCount(1) : ItemStack.EMPTY;
        // Existing drives can hold more than the new threshold. Keep the saved amount intact.
        amount = bound() ? Math.max(0, data.getInt("Amount")) : 0;
    }

    @Override
    protected void saveAdditional(CompoundTag root, HolderLookup.Provider access) {
        super.saveAdditional(root, access);
        root.put(DATA, contents(access));
    }

    @Override
    protected void loadAdditional(CompoundTag root, HolderLookup.Provider access) {
        super.loadAdditional(root, access);
        readContents(root.getCompound(DATA), access);
    }

    static void tick(ServerLevel level, StorageDrive drive) {
        if (Math.floorMod(level.getGameTime() + drive.worldPosition.asLong(), 20) != 0) {
            return;
        }
        StorageNetwork storage = NetworkWorld.get(level).storage;
        boolean connected = storage.updateDrive(drive);
        var state = drive.getBlockState();
        if (connected != state.getValue(StorageDriveBlock.CONNECTED)) {
            level.setBlock(drive.worldPosition, state.setValue(StorageDriveBlock.CONNECTED, connected), Block.UPDATE_CLIENTS);
        }
    }
}
