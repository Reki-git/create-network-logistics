package dev.createnetworklogistics;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

final class BeaconMapItem extends MapItem {
    private static final String TIER = "BeaconMapTier";
    private static final Map<ServerPlayer, EnumMap<InteractionHand, BeaconMapWarmup>> WARMUPS = new WeakHashMap<>();
    private static final Map<ServerPlayer, EnumMap<InteractionHand, BeaconMapView.Query>> LAST_QUERIES = new WeakHashMap<>();

    BeaconMapItem() {
        super(new Properties().stacksTo(1));
    }

    static int tier(ItemStack stack) {
        return BeaconMapView.normalizedTier(stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getInt(TIER));
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> text, TooltipFlag flags) {}

    @Override
    public boolean shouldCauseReequipAnimation(ItemStack oldStack, ItemStack newStack, boolean slotChanged) {
        return slotChanged || !(newStack.getItem() instanceof BeaconMapItem);
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {}

    static Object selection(Player player, InteractionHand hand) {
        if (!(player.getItemInHand(hand).getItem() instanceof BeaconMapItem)) {
            return null;
        }
        return hand == InteractionHand.MAIN_HAND ? Integer.valueOf(player.getInventory().selected) : InteractionHand.OFF_HAND;
    }

    static void tickHeld(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        var main = selection(player, InteractionHand.MAIN_HAND);
        var off = selection(player, InteractionHand.OFF_HAND);
        if (player.isSpectator() || main == null && off == null) {
            WARMUPS.remove(player);
            LAST_QUERIES.remove(player);
            return;
        }
        var warmups = WARMUPS.computeIfAbsent(player, unused -> new EnumMap<>(InteractionHand.class));
        var last = LAST_QUERIES.computeIfAbsent(player, unused -> new EnumMap<>(InteractionHand.class));
        for (InteractionHand hand : InteractionHand.values()) {
            var warmup = warmups.computeIfAbsent(hand, unused -> new BeaconMapWarmup());
            Object selection = hand == InteractionHand.MAIN_HAND ? main : off;
            var level = player.serverLevel();
            warmup.observe(selection, level, player.tickCount);
            if (!warmup.ready(selection, level, player.tickCount)) {
                last.remove(hand);
                continue;
            }
            int tier = tier(player.getItemInHand(hand));
            if (player.containerMenu instanceof BeaconMapMenu
                    || hand == InteractionHand.OFF_HAND && ready(player, InteractionHand.MAIN_HAND)
                    && tier == tier(player.getMainHandItem())
                    || !NetworkRegistry.hasChannel(player.connection, NetworkPackets.BeaconMapData.TYPE.id())
                    || !warmup.startQuery(selection, level, player.tickCount)) {
                continue;
            }
            var query = BeaconMapView.query(player, tier, level);
            if (!query.equals(last.put(hand, query))) {
                var view = BeaconMapView.build(player, query, List.of());
                var data = view.save();
                data.putInt("HeldHand", hand.ordinal());
                data.putInt("HeldSlot", player.getInventory().selected);
                PacketDistributor.sendToPlayer(player, new NetworkPackets.BeaconMapData(-1, data));
            }
        }
    }

    static boolean ready(ServerPlayer player, InteractionHand hand) {
        var hands = WARMUPS.get(player);
        var warmup = hands == null ? null : hands.get(hand);
        return warmup != null && warmup.ready(selection(player, hand), player.serverLevel(), player.tickCount);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        interact(player, hand, stack);
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext context) {
        if (context.getPlayer() == null) {
            return InteractionResult.PASS;
        }
        interact(context.getPlayer(), context.getHand(), stack);
        return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
    }

    private static void interact(Player user, InteractionHand hand, ItemStack stack) {
        if (user instanceof ServerPlayer player && !player.isSpectator()) {
            if (player.isShiftKeyDown()) {
                BeaconMapMenu.open(player, hand, stack);
            } else {
                int next = BeaconMapView.nextTier(tier(stack));
                CustomData.update(DataComponents.CUSTOM_DATA, stack, data -> data.putInt(TIER, next));
                player.displayClientMessage(Component.translatable("logistics.beacon_map.tier_banner",
                        BeaconMapView.tierName(next)), true);
            }
        }
    }

}
