package dev.createnetworklogistics;

import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.packager.PackagerItemHandler;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

final class TickerPackages {
    enum Dispatch {
        SENT(""), NO_ROUTE("ticker_no_destination"), ROUTER_FULL("ticker_router_full"), QUEUE_FULL("ticker_queue_full");

        final String issue;

        Dispatch(String issue) { this.issue = issue; }
    }

    private record Destination(NetworkNode ticker, List<NetworkNode> path) {}

    static Dispatch dispatch(PassiveNode from, ItemStack box, boolean simulate) {
        if (!PackageItem.isPackage(box) || PackageItem.getAddress(box).isBlank()) {
            return Dispatch.NO_ROUTE;
        }
        NetworkWorld world = NetworkWorld.get(from.level());
        if (!world.transfers.canQueue(from.settings().owner)) {
            return Dispatch.QUEUE_FULL;
        }
        var candidates = world.nodes(DeviceType.Family.TICKER).stream()
                .filter(node -> node instanceof PassiveNode ticker && ticker != from && ticker.online()
                        && ticker.settings().accepting && ticker.settings().accessible(from.settings().owner)
                        && ticker.tickerAddress().matches(box))
                .toList();
        var source = Transfers.Endpoint.node(from);
        List<Destination> matches = reachable(world, from, source, candidates, false);
        if (matches.isEmpty() && !candidates.isEmpty() && world.hasMovingNodes()) {
            matches = reachable(world, from, source, candidates, true);
        }
        if (matches.size() != 1) {
            return Dispatch.NO_ROUTE;
        }
        Destination target = matches.getFirst();
        if (!world.transfers.packageRoom(target.path)) {
            return Dispatch.ROUTER_FULL;
        }
        return simulate || world.transfers.add(Transfers.Kind.PACKAGE, source, Transfers.Endpoint.node(target.ticker),
                from.settings().owner, box, FluidStack.EMPTY, target.path, from.level()) ? Dispatch.SENT : Dispatch.QUEUE_FULL;
    }

    private static List<Destination> reachable(NetworkWorld world, PassiveNode from, Transfers.Endpoint source,
                                               List<NetworkNode> candidates, boolean aircraft) {
        var matches = new ArrayList<Destination>(2);
        for (NetworkNode ticker : candidates) {
            var path = world.transfers.route(source, Transfers.Endpoint.node(ticker), from.level(), aircraft);
            if (!path.isEmpty()) {
                matches.add(new Destination(ticker, path));
                if (matches.size() == 2) {
                    break;
                }
            }
        }
        return matches;
    }

    static void tick(PassiveNode ticker) {
        NetworkWorld world = NetworkWorld.get(ticker.level());
        var buffer = ticker.tickerInventory();
        Direction support = ticker.facing();
        IItemHandler source = inventoryAt(ticker.level(), ticker.pos().relative(support), support.getOpposite());
        List<IItemHandler> outputs = null;
        String issue = source == null ? "ticker_no_container" : "";
        for (int slot = 0; slot < buffer.getSlots(); slot++) {
            ItemStack box = buffer.getStackInSlot(slot);
            if (box.isEmpty()) {
                continue;
            }
            if (ticker.tickerAddress().matches(box)) {
                if (!ticker.settings().accepting) {
                    continue;
                }
                if (outputs == null) {
                    outputs = outputInventories(ticker, support, source);
                }
                if (push(outputs, box.copyWithCount(1))) {
                    buffer.extractItem(slot, 1, false);
                } else if (!outputs.isEmpty() && issue.isEmpty()) {
                    issue = "ticker_output_full";
                }
            } else {
                var result = dispatch(ticker, box.copyWithCount(1), false);
                if (result == Dispatch.SENT) {
                    buffer.extractItem(slot, 1, false);
                } else if (issue.isEmpty() || result == Dispatch.ROUTER_FULL) {
                    issue = result.issue;
                }
            }
        }
        String pullIssue = source == null ? "" : pull(ticker, source, world);
        if (!pullIssue.isEmpty() && (issue.isEmpty() || pullIssue.equals("ticker_router_full"))) {
            issue = pullIssue;
        }
        if (issue.equals("ticker_no_destination") && !world.hasMovingNodes() && Routes.tickerRouters(world, ticker, false).isEmpty()) {
            issue = ticker.settings().router == null ? "ticker_no_router" : "ticker_bound_router_unavailable";
        }
        ticker.tickerIssue(issue);
    }

    private static String pull(PassiveNode ticker, IItemHandler source, NetworkWorld world) {
        String issue = "";
        for (int slot = 0; slot < source.getSlots(); slot++) {
            ItemStack preview = source.extractItem(slot, 1, true);
            if (!PackageItem.isPackage(preview) || ticker.tickerAddress().matches(preview)) {
                continue;
            }
            var result = dispatch(ticker, preview, true);
            if (result != Dispatch.SENT) {
                if (issue.isEmpty() || result == Dispatch.ROUTER_FULL) {
                    issue = result.issue;
                }
                continue;
            }
            ItemStack box = source.extractItem(slot, 1, false);
            if (box.isEmpty()) {
                continue;
            }
            if (!PackageItem.isPackage(box) || ticker.tickerAddress().matches(box)
                    || dispatch(ticker, box, false) != Dispatch.SENT) {
                // Inserting into a packager starts unpacking, so keep a failed dispatch sealed in the ticker buffer.
                ItemStack remaining = source instanceof PackagerItemHandler ? box : source.insertItem(slot, box, false);
                remaining = ItemHandlerHelper.insertItem(ticker.tickerInventory(), remaining, false);
                world.transfers.recover(ticker.settings().owner, remaining);
            }
            return issue;
        }
        return issue;
    }

    static boolean accept(PassiveNode ticker, ItemStack box) {
        var buffer = ticker.tickerInventory();
        return ticker.settings().accepting && ticker.tickerAddress().matches(box)
                && ItemHandlerHelper.insertItem(buffer, box, true).isEmpty()
                && ItemHandlerHelper.insertItem(buffer, box, false).isEmpty();
    }

    private static boolean push(List<IItemHandler> neighbours, ItemStack box) {
        for (IItemHandler handler : neighbours) {
            if (ItemHandlerHelper.insertItem(handler, box, true).isEmpty()
                    && ItemHandlerHelper.insertItem(handler, box, false).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static List<IItemHandler> outputInventories(PassiveNode ticker, Direction support, IItemHandler attached) {
        List<IItemHandler> inventories = new ArrayList<>();
        if (attached != null) {
            inventories.add(attached);
        }
        for (Direction side : Direction.values()) {
            if (side == support) {
                continue;
            }
            IItemHandler inventory = inventoryAt(ticker.level(), ticker.pos().relative(side), side.getOpposite());
            if (inventory != null) {
                inventories.add(inventory);
            }
        }
        return inventories;
    }

    static IItemHandler inventoryAt(Level level, BlockPos pos, Direction face) {
        return level.hasChunkAt(pos) && !(level.getBlockEntity(pos) instanceof PassiveNode)
                ? level.getCapability(Capabilities.ItemHandler.BLOCK, pos, face) : null;
    }

    private TickerPackages() {}
}
