package dev.createnetworklogistics;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;

final class StorageDriveMenu extends AbstractContainerMenu {
    static final int SAMPLE_X = 80, SAMPLE_Y = 30;

    private final StorageDrive drive;
    private final BlockPos pos;
    private final Player owner;
    private CompoundTag last;
    private CompoundTag view = new CompoundTag();

    StorageDriveMenu(int id, Inventory inventory, RegistryFriendlyByteBuf buffer) {
        this(id, inventory, null, buffer.readBlockPos());
    }

    StorageDriveMenu(int id, Inventory inventory, StorageDrive drive) {
        this(id, inventory, drive, drive.getBlockPos());
    }

    private StorageDriveMenu(int id, Inventory inventory, StorageDrive drive, BlockPos pos) {
        super(NetworkContent.DRIVE_MENU.get(), id);
        this.drive = drive;
        this.pos = pos;
        owner = inventory.player;
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 9; column++) {
                addSlot(new Slot(inventory, 9 + row * 9 + column, 8 + column * 18, 86 + row * 18));
            }
        }
        for (int column = 0; column < 9; column++) {
            addSlot(new Slot(inventory, column, 8 + column * 18, 144));
        }
    }

    @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }

    @Override
    public boolean stillValid(Player player) {
        return player.canInteractWithBlock(pos, 4)
                && (drive == null || !drive.isRemoved() && player.level().getBlockEntity(pos) == drive);
    }

    ItemStack item() { return ItemStack.parseOptional(owner.registryAccess(), view.getCompound("Item")); }
    FluidStack fluid() { return FluidStack.parseOptional(owner.registryAccess(), view.getCompound("Fluid")); }
    int amount() { return view.getInt("Amount"); }
    boolean connected() { return view.getBoolean("Connected"); }
    boolean empty() { return !view.contains("Item") && !view.contains("Fluid"); }

    void receive(CompoundTag snapshot) {
        view = snapshot;
    }

    void configure(CompoundTag sample) {
        if (drive == null || owner.isSpectator() || !stillValid(owner)) {
            return;
        }
        ItemStack selected = sample.isEmpty() ? getCarried()
                : ItemStack.parseOptional(owner.registryAccess(), sample.getCompound("Item"));
        FluidStack liquid = FluidStack.parseOptional(owner.registryAccess(), sample.getCompound("Fluid"));
        drive.bind(selected, liquid);
        broadcastChanges();
    }

    void sendSample(ItemStack stack, FluidStack liquid) {
        var sample = new CompoundTag();
        if (!liquid.isEmpty()) {
            sample.put("Fluid", liquid.copyWithAmount(1).save(owner.registryAccess()));
        } else if (!stack.isEmpty()) {
            sample.put("Item", stack.copyWithCount(1).save(owner.registryAccess()));
        }
        PacketDistributor.sendToServer(new NetworkPackets.DriveSelection(containerId, sample));
    }

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (drive != null && owner instanceof ServerPlayer player && stillValid(player)) {
            var snapshot = drive.contents(player.registryAccess());
            snapshot.putBoolean("Connected", drive.getBlockState().getValue(StorageDriveBlock.CONNECTED));
            if (!snapshot.equals(last)) {
                last = snapshot;
                PacketDistributor.sendToPlayer(player, new NetworkPackets.DriveView(containerId, snapshot));
            }
        }
    }
}
