package dev.createnetworklogistics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.fluids.FluidStack;

final class NetworkRecord implements NetworkNode {
    private final NetworkWorld world;
    private State state;
    private final Settings settings = new Settings();

    record State(DeviceType type, ResourceKey<Level> dimension, BlockPos pos, Vec3 location, boolean moving,
                 float speed, boolean working, CompoundTag configuration) {}

    record Stock(List<StorageNetwork.Stock> items, List<StorageNetwork.FluidStock> fluids) {
        static final Stock EMPTY = new Stock(List.of(), List.of());

        boolean sameContents(Stock other) {
            if (items.size() != other.items.size() || fluids.size() != other.fluids.size()) {
                return false;
            }
            for (int i = 0; i < items.size(); i++) {
                var a = items.get(i);
                var b = other.items.get(i);
                if (a.count() != b.count() || a.infinite() != b.infinite() || !ItemStack.matches(a.stack(), b.stack())) {
                    return false;
                }
            }
            for (int i = 0; i < fluids.size(); i++) {
                var a = fluids.get(i);
                var b = other.fluids.get(i);
                if (a.count() != b.count() || a.infinite() != b.infinite() || a.priming() != b.priming()
                        || !FluidStack.isSameFluidSameComponents(a.stack(), b.stack())) {
                    return false;
                }
            }
            return true;
        }
    }

    private Stock stock;

    NetworkRecord(NetworkWorld world, State state, Stock stock) {
        this.world = world;
        this.state = state;
        this.stock = stock;
        settings.read(state.configuration());
    }

    @Override public BlockEntity entity() { return null; }
    @Override public DeviceType type() { return state.type(); }
    @Override public Settings settings() { return settings; }
    @Override public ServerLevel level() { return world.level(state.dimension()); }
    @Override public BlockPos pos() { return state.pos(); }
    @Override public Vec3 location() { return state.location(); }
    @Override public boolean active() { return level() != null; }
    @Override public boolean online() { return state.working() && type().acceptsSpeed(state.speed()) && active(); }
    @Override public double rate() { return online() ? PoweredNode.rateAt(type(), state.speed()) : 0; }

    ResourceKey<Level> dimension() { return state.dimension(); }
    boolean moving() { return state.moving(); }
    Stock stock() { return stock; }
    CompoundTag configuration() { return state.configuration(); }

    boolean matches(State current, Stock currentStock) {
        return state.equals(current) && (stock == currentStock || stock.sameContents(currentStock));
    }

    boolean routingChanged(State current) {
        return state.working() != current.working() || state.speed() != current.speed() || state.moving() != current.moving()
                || !state.dimension().equals(current.dimension()) || !state.pos().equals(current.pos())
                || !current.moving() && !state.location().equals(current.location())
                || !state.configuration().equals(current.configuration());
    }

    void update(State current, Stock currentStock) {
        if (!state.configuration().equals(current.configuration())) {
            settings.read(current.configuration());
        }
        state = current;
        stock = currentStock;
    }

    boolean updateLocation(Vec3 point) {
        if (state.location().equals(point)) {
            return false;
        }
        state = new State(state.type(), state.dimension(), state.pos(), point, state.moving(), state.speed(),
                state.working(), state.configuration());
        return true;
    }

    CompoundTag save(HolderLookup.Provider access) {
        var data = state.configuration().copy();
        data.putString("Type", type().id);
        data.putString("Dimension", state.dimension().location().toString());
        data.putLong("Pos", pos().asLong());
        data.putDouble("X", location().x);
        data.putDouble("Y", location().y);
        data.putDouble("Z", location().z);
        data.putBoolean("Moving", moving());
        data.putFloat("Speed", state.speed());
        data.putBoolean("Working", state.working());
        var items = new ListTag();
        stock.items().forEach(entry -> items.add(stockEntry(entry.stack().save(access), entry.count(), entry.infinite())));
        data.put("Items", items);
        var fluids = new ListTag();
        for (var entry : stock.fluids()) {
            var fluid = stockEntry(entry.stack().save(access), entry.count(), entry.infinite());
            if (entry.priming() > 0) {
                fluid.putLong("Priming", entry.priming());
            }
            fluids.add(fluid);
        }
        data.put("Fluids", fluids);
        return data;
    }

    static NetworkRecord read(NetworkWorld world, CompoundTag data, HolderLookup.Provider access) {
        ResourceLocation dimension = ResourceLocation.tryParse(data.getString("Dimension"));
        String savedId = data.getString("Type");
        String id = savedId.equals("creative_router") ? DeviceType.DIMENSIONAL_ROUTER.id : savedId;
        DeviceType type = Arrays.stream(DeviceType.values()).filter(candidate -> candidate.powered() && candidate.id.equals(id))
                .findFirst().orElse(null);
        if (dimension == null || type == null || !data.getCompound("Logistics").hasUUID("Id")) {
            return null;
        }
        var configuration = new CompoundTag();
        configuration.put("Logistics", data.getCompound("Logistics").copy());
        var state = new State(type, ResourceKey.create(Registries.DIMENSION, dimension), BlockPos.of(data.getLong("Pos")),
                new Vec3(data.getDouble("X"), data.getDouble("Y"), data.getDouble("Z")), data.getBoolean("Moving"),
                data.getFloat("Speed"), data.getBoolean("Working"), configuration);
        var items = new ArrayList<StorageNetwork.Stock>();
        for (Tag raw : data.getList("Items", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) raw;
            ItemStack.parse(access, entry.getCompound("Stack")).ifPresent(stack -> items.add(
                    new StorageNetwork.Stock(stack, entry.getLong("Count"), entry.getBoolean("Infinite"))));
        }
        var fluids = new ArrayList<StorageNetwork.FluidStock>();
        for (Tag raw : data.getList("Fluids", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) raw;
            FluidStack.parse(access, entry.getCompound("Stack")).ifPresent(stack -> fluids.add(
                    new StorageNetwork.FluidStock(stack, entry.getLong("Count"), entry.getBoolean("Infinite"),
                            entry.getLong("Priming"))));
        }
        return new NetworkRecord(world, state, new Stock(List.copyOf(items), List.copyOf(fluids)));
    }

    private static CompoundTag stockEntry(Tag stack, long count, boolean infinite) {
        var entry = new CompoundTag();
        entry.put("Stack", stack);
        entry.putLong("Count", count);
        entry.putBoolean("Infinite", infinite);
        return entry;
    }
}
