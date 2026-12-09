package dev.createnetworklogistics;

import java.util.List;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

final class BeaconMapMenu extends AbstractContainerMenu {
    private final InteractionHand hand;
    private final ItemStack openedStack;
    private final ServerPlayer player;
    private final List<String> dimensions;
    private int dimensionIndex;
    private int nextRefresh;
    private int request;
    private int sentRequest = -1;
    private BeaconMapView.Viewport viewport;
    private BeaconMapView.Query lastQuery;
    private BeaconMapView lastSent;
    BeaconMapView view;

    BeaconMapMenu(int id, Inventory inventory, RegistryFriendlyByteBuf buffer) {
        this(id, inventory.player, buffer.readEnum(InteractionHand.class), ItemStack.EMPTY);
    }

    private BeaconMapMenu(int id, Player owner, InteractionHand hand, ItemStack stack) {
        super(NetworkContent.BEACON_MAP_MENU.get(), id);
        this.hand = hand;
        player = owner instanceof ServerPlayer serverPlayer ? serverPlayer : null;
        openedStack = player == null ? owner.getItemInHand(hand) : stack;
        dimensions = player == null ? List.of() : BeaconMapView.dimensions(player);
        dimensionIndex = player == null ? 0 : Math.max(0, dimensions.indexOf(player.serverLevel().dimension().location().toString()));
    }

    static void open(ServerPlayer player, InteractionHand hand, ItemStack stack) {
        if (NetworkRegistry.hasChannel(player.connection, NetworkPackets.BeaconMapData.TYPE.id())) {
            player.openMenu(new SimpleMenuProvider((id, inventory, owner) -> new BeaconMapMenu(id, owner, hand, stack),
                    stack.getHoverName()), buffer -> buffer.writeEnum(hand));
        }
    }

    int tier() {
        return view == null ? BeaconMapItem.tier(openedStack) : view.tier();
    }

    @Override
    public boolean stillValid(Player viewer) {
        ItemStack held = viewer.getItemInHand(hand);
        return held.getItem() instanceof BeaconMapItem && (player == null || held == openedStack);
    }

    @Override
    public ItemStack quickMoveStack(Player viewer, int slot) {
        return ItemStack.EMPTY;
    }

    void setViewport(NetworkPackets.BeaconMapViewport incoming) {
        if (incoming.request() <= request || incoming.dimension() < 0 || incoming.dimension() >= dimensions.size()
                || !Double.isFinite(incoming.x()) || !Double.isFinite(incoming.z())
                || !Double.isFinite(incoming.span()) || incoming.span() < 0) {
            return;
        }
        request = incoming.request();
        dimensionIndex = incoming.dimension();
        viewport = incoming.span() == 0 ? null : BeaconMapView.Viewport.of(incoming.x(), incoming.z(), incoming.span());
        nextRefresh = Math.min(nextRefresh, player.tickCount + 4);
    }

    void requestViewport(int dimension, BeaconMapView.Viewport viewport) {
        PacketDistributor.sendToServer(new NetworkPackets.BeaconMapViewport(containerId, ++request, dimension,
                viewport == null ? 0 : viewport.center().x, viewport == null ? 0 : viewport.center().z,
                viewport == null ? 0 : viewport.span()));
    }

    void receive(BeaconMapView snapshot, int revision) {
        if (revision == request) {
            view = snapshot;
        }
    }

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (player != null && stillValid(player) && BeaconMapItem.ready(player, hand) && player.tickCount >= nextRefresh) {
            nextRefresh = player.tickCount + BeaconMapWarmup.TICKS;
            updateView();
        }
    }

    private void updateView() {
        var key = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(dimensions.get(dimensionIndex)));
        ServerLevel level = player.serverLevel().getServer().getLevel(key);
        if (level != null) {
            var query = BeaconMapView.query(player, BeaconMapItem.tier(openedStack), level, viewport, true);
            if (sentRequest == request && query.equals(lastQuery)) {
                return;
            }
            lastQuery = query;
            BeaconMapView current = BeaconMapView.build(player, query, dimensions);
            if (sentRequest != request || !current.equals(lastSent)) {
                lastSent = current;
                sentRequest = request;
                var data = current.save();
                data.putInt("Request", request);
                PacketDistributor.sendToPlayer(player, new NetworkPackets.BeaconMapData(containerId, data));
            }
        }
    }
}
