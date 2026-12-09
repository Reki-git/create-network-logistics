package dev.createnetworklogistics;

import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.logistics.packager.PackagerBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.wrapper.EmptyItemHandler;

final class PoweredNode extends KineticBlockEntity implements NetworkNode {
    static final int MINIMUM_RPM = 128;
    static final int FULL_SPEED_RPM = 256;
    private final Settings settings = new Settings();
    private final DeviceType type;
    private boolean lastOnline;
    final BeaconMotion beaconMotion;
    private boolean beamHidden;

    boolean beamHidden() { return beamHidden; }

    void toggleBeam() {
        beamHidden = !beamHidden;
        setChanged();
        sendData();
    }

    PoweredNode(BlockPos pos, BlockState state) {
        super(NetworkContent.POWERED.get(), pos, state);
        type = ((PoweredDeviceBlock) state.getBlock()).type;
        beaconMotion = type.family == DeviceType.Family.BEACON ? new BeaconMotion() : null;
        settings.shared = type.family == DeviceType.Family.BEACON;
    }

    @Override public BlockEntity entity() { return this; }
    @Override public DeviceType type() { return type; }
    @Override public Settings settings() { return settings; }

    IItemHandler packagerInventory(Direction side) {
        if (type.family != DeviceType.Family.SERVER || !type.items) {
            return null;
        }
        // Create checks for an unsided inventory before placing the packager.
        if (side == null) {
            return EmptyItemHandler.INSTANCE;
        }
        if (!StorageConnections.serverFace(getBlockState(), side)) {
            return null;
        }
        return new StorageItemAccess(() -> hasAttachedPackager(side) ? this : null);
    }

    private boolean hasAttachedPackager(Direction side) {
        if (!(level instanceof ServerLevel serverLevel) || isRemoved() || !StorageConnections.serverFace(getBlockState(), side)) {
            return false;
        }
        BlockPos position = worldPosition.relative(side);
        if (!serverLevel.hasChunkAt(position)) {
            return false;
        }
        BlockState adjacent = serverLevel.getBlockState(position);
        return adjacent.getBlock() instanceof PackagerBlock && adjacent.getValue(PackagerBlock.FACING) == side;
    }

    IFluidHandler packagerFluidInventory(Direction side) {
        if (type.family != DeviceType.Family.SERVER || !type.fluids || side == null
                || !StorageConnections.serverFace(getBlockState(), side)) {
            return null;
        }
        return new StorageFluidAccess(() -> hasAttachedPackager(side)
                && FluidLogisticsSupport.isPackager(level.getBlockState(worldPosition.relative(side))) ? this : null);
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel serverLevel && !isVirtual()) {
            NetworkWorld.get(serverLevel).track(this);
            if (getBlockState().getBlock() instanceof ServerBlock) {
                serverLevel.scheduleTick(worldPosition, getBlockState().getBlock(), 1);
            }
        }
    }

    @Override
    public void onChunkUnloaded() {
        if (level instanceof ServerLevel serverLevel && !isVirtual()) {
            NetworkWorld.get(serverLevel).unload(this);
        }
        super.onChunkUnloaded();
    }

    @Override
    public boolean online() {
        return active() && working();
    }

    boolean working() { return !isOverStressed() && type.acceptsSpeed(getSpeed()); }

    @Override
    public double rate() {
        return online() ? rateAt(type, getSpeed()) : 0;
    }

    static double rateAt(DeviceType type, float speed) {
        return type.capacity * Math.min(Math.abs(speed) / (double) FULL_SPEED_RPM, 1d);
    }

    @Override
    public void tick() {
        super.tick();
        if (beaconMotion != null && level != null && level.isClientSide) {
            beaconMotion.tick(getBlockState().getValue(PoweredDeviceBlock.ACTIVE));
        }
        if (!(level instanceof ServerLevel serverLevel) || isVirtual()) {
            return;
        }
        var world = NetworkWorld.get(serverLevel);
        world.track(this);
        boolean online = online();
        boolean started = online && !lastOnline;
        if (lastOnline != online) {
            lastOnline = online;
            world.invalidateRoutes();
            world.invalidateStorage();
            serverLevel.invalidateCapabilities(worldPosition);
        }
        if (online != getBlockState().getValue(PoweredDeviceBlock.ACTIVE)) {
            serverLevel.setBlock(worldPosition, getBlockState().setValue(PoweredDeviceBlock.ACTIVE, online), 2);
        }
        if (online && type.family == DeviceType.Family.SERVER
                && (started || Math.floorMod(serverLevel.getGameTime(), 100) == Math.floorMod(worldPosition.hashCode(), 100))) {
            world.rememberServer(this);
        }
        world.updateRelay(this, false);
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider access, boolean clientPacket) {
        super.read(tag, access, clientPacket);
        settings.read(tag);
        beamHidden = tag.getBoolean("BeaconBeamHidden");
        if (!clientPacket && type.family == DeviceType.Family.BEACON && !tag.getCompound("Logistics").contains("BeaconSharing")) {
            settings.shared = true;
        }
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider access, boolean clientPacket) {
        super.write(tag, access, clientPacket);
        if (beamHidden) {
            tag.putBoolean("BeaconBeamHidden", true);
        }
        if (!clientPacket) {
            settings.write(tag);
            if (type.family == DeviceType.Family.BEACON) {
                tag.getCompound("Logistics").putBoolean("BeaconSharing", true);
            }
        }
    }
}
