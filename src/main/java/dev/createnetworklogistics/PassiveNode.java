package dev.createnetworklogistics;

import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.filter.FilterItemStack;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;

final class PassiveNode extends SmartBlockEntity implements NetworkNode, IHaveGoggleInformation {
    private final DeviceType type;
    private final Settings settings = new Settings();
    private long nextPackagePoll;
    private final ItemStackHandler tickerInventory;
    private TickerAddress tickerAddress = TickerAddress.compile("", false);
    private String tickerIssue = "";

    PassiveNode(BlockPos pos, BlockState state) {
        super(NetworkContent.PASSIVE.get(), pos, state);
        type = ((DeviceBlock) state.getBlock()).type;
        tickerInventory = type.family == DeviceType.Family.TICKER ? new ItemStackHandler(NetworkMenu.TICKER_PACKAGE_SLOTS) {
            @Override
            public int getSlotLimit(int slot) {
                return 1;
            }

            @Override
            public boolean isItemValid(int slot, ItemStack stack) {
                return PackageItem.isPackage(stack);
            }

            @Override
            protected void onContentsChanged(int slot) {
                setChanged();
            }
        } : null;
        if (tickerInventory != null) {
            settings.shared = true;
        }
    }

    @Override public BlockEntity entity() { return this; }
    @Override public DeviceType type() { return type; }
    @Override public Settings settings() { return settings; }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
        if (getBlockState().getBlock() instanceof AccessInterfaceBlock) {
            behaviours.add(new FilteringBehaviour(this, new AccessFilterSlot()) {
                @Override
                public boolean bypassesInput(ItemStack stack) {
                    return NodeAccess.storageConnector(stack) || super.bypassesInput(stack);
                }
            }.withCallback(stack -> {
                if (level instanceof ServerLevel serverLevel) {
                    NetworkWorld.get(serverLevel).invalidateStorage();
                }
            }));
        }
    }

    boolean allowsItem(ItemStack stack) {
        FilteringBehaviour filter = getBehaviour(FilteringBehaviour.TYPE);
        return filter == null || filter.test(stack);
    }

    boolean hasItemFilter() {
        FilteringBehaviour filter = getBehaviour(FilteringBehaviour.TYPE);
        return filter != null && !filter.getFilter().isEmpty();
    }

    FilterItemStack.ListFilterItemStack listFilter() {
        FilteringBehaviour filter = getBehaviour(FilteringBehaviour.TYPE);
        if (filter != null && FilterItemStack.of(filter.getFilter()) instanceof FilterItemStack.ListFilterItemStack list
                && !list.isBlacklist) {
            return list;
        }
        return null;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (getBlockState().getBlock() instanceof ConnectedStorageBlock && level instanceof ServerLevel serverLevel) {
            serverLevel.scheduleTick(worldPosition, getBlockState().getBlock(), 1);
        }
    }

    Direction facing() {
        return getBlockState().getValue(BlockStateProperties.FACING);
    }

    @Override
    public void tick() {
        super.tick();
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        switch (type.family) {
            case TERMINAL, TICKER -> NetworkWorld.get(serverLevel).track(this);
            default -> { return; }
        }
        if (tickerInventory != null && serverLevel.getGameTime() >= nextPackagePoll) {
            nextPackagePoll = serverLevel.getGameTime() + 4;
            TickerPackages.tick(this);
        }
    }

    IItemHandler itemHandler(Direction side) {
        if (tickerInventory != null && side != null && level != null) {
            BlockPos neighbour = worldPosition.relative(side);
            if (level.hasChunkAt(neighbour) && level.getBlockState(neighbour).getBlock() instanceof StorageBusBlock) {
                return null;
            }
        }
        return tickerInventory;
    }

    ItemStackHandler tickerInventory() {
        return tickerInventory;
    }

    TickerAddress tickerAddress() {
        return tickerAddress;
    }

    void configureTicker(String address, boolean regex) {
        tickerAddress = TickerAddress.compile(address, regex);
        settings.address = address;
        changed();
    }

    void tickerIssue(String issue) {
        if (!issue.equals(tickerIssue)) {
            tickerIssue = issue;
            sendData();
        }
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean sneaking) {
        if (type.family != DeviceType.Family.TICKER || tickerIssue.isEmpty()) {
            return false;
        }
        tooltip.add(Component.literal("    ").append(Component.translatable("logistics.gui." + tickerIssue)
                .withStyle(ChatFormatting.GOLD)));
        return true;
    }

    @Override
    protected void read(CompoundTag root, HolderLookup.Provider access, boolean clientPacket) {
        super.read(root, access, clientPacket);
        if (clientPacket) {
            tickerIssue = root.getString("TickerIssue");
            return;
        }
        settings.read(root);
        if (tickerInventory != null) {
            settings.shared = true;
            settings.destination = null;
            if (settings.address.isEmpty()) {
                settings.address = settings.name;
            }
            settings.name = "";
            try {
                tickerAddress = TickerAddress.compile(settings.address, root.getBoolean("RegexIntercept"));
            } catch (java.util.regex.PatternSyntaxException ignored) {
                tickerAddress = TickerAddress.compile(settings.address, false);
            }
            if (root.contains("TickerPackages")) {
                tickerInventory.deserializeNBT(access, root.getCompound("TickerPackages"));
            }
        }
    }

    @Override
    protected void write(CompoundTag root, HolderLookup.Provider access, boolean clientPacket) {
        super.write(root, access, clientPacket);
        if (clientPacket) {
            if (!tickerIssue.isEmpty()) {
                root.putString("TickerIssue", tickerIssue);
            }
            return;
        }
        settings.write(root);
        if (tickerInventory != null) {
            root.putBoolean("RegexIntercept", tickerAddress.regex() != null);
            root.put("TickerPackages", tickerInventory.serializeNBT(access));
        }
    }
}
