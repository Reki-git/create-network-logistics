package dev.createnetworklogistics;

import com.simibubi.create.content.logistics.BigItemStack;
import java.util.List;
import java.util.function.Supplier;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

final class StorageFluidAccess implements IFluidHandler {
    private final Supplier<NetworkNode> source;
    private List<StorageNetwork.FluidStock> snapshot = List.of();
    private NetworkNode scannedSource;
    private long tick;
    private long revision;

    StorageFluidAccess(Supplier<NetworkNode> source) {
        this.source = source;
    }

    private List<StorageNetwork.FluidStock> stock() {
        NetworkNode server = source.get();
        if (server == null || !server.online()) {
            scannedSource = null;
            snapshot = List.of();
            return snapshot;
        }
        var world = NetworkWorld.get(server.level());
        long now = server.level().getGameTime();
        if (scannedSource != server || tick != now || revision != world.storageRevision()) {
            scannedSource = server;
            tick = now;
            revision = world.storageRevision();
            snapshot = world.storage.fluids(server).stream().filter(entry -> entry.count() > 0).toList();
        }
        return snapshot;
    }

    @Override public int getTanks() { return stock().size(); }

    @Override
    public FluidStack getFluidInTank(int tank) {
        var entries = stock();
        if (tank < 0 || tank >= entries.size()) {
            return FluidStack.EMPTY;
        }
        var entry = entries.get(tank);
        return entry.stack().copyWithAmount(StorageNetwork.createStockCount(entry.count(), entry.infinite()));
    }

    @Override public int getTankCapacity(int tank) { return tank >= 0 && tank < getTanks() ? BigItemStack.INF : 0; }

    @Override public boolean isFluidValid(int tank, FluidStack stack) { return tank >= 0 && tank < getTanks() && !stack.isEmpty(); }

    @Override
    public int fill(FluidStack stack, FluidAction action) {
        NetworkNode server = source.get();
        if (server == null || stack.isEmpty()) {
            return 0;
        }
        int amount = NetworkWorld.get(server.level()).storage.fill(server, stack, action);
        if (action.execute()) {
            scannedSource = null;
        }
        return amount;
    }

    @Override
    public FluidStack drain(FluidStack stack, FluidAction action) {
        NetworkNode server = source.get();
        if (server == null || stack.isEmpty()) {
            return FluidStack.EMPTY;
        }
        FluidStack drained = NetworkWorld.get(server.level()).storage.drain(server, stack, action);
        if (action.execute()) {
            scannedSource = null;
        }
        return drained;
    }

    @Override
    public FluidStack drain(int amount, FluidAction action) {
        NetworkNode server = source.get();
        if (server == null) {
            return FluidStack.EMPTY;
        }
        FluidStack drained = NetworkWorld.get(server.level()).storage.drain(server, amount, action);
        if (action.execute()) {
            scannedSource = null;
        }
        return drained;
    }
}
