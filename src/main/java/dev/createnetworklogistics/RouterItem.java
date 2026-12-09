package dev.createnetworklogistics;

import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

final class RouterItem extends BlockItem {
    private static final String BOUND_ID = "LogisticsRouter";
    private static final String BOUND_PREVIEW = "LogisticsRouterPreview";
    private final DeviceType type;

    RouterItem(Block block, DeviceType type) {
        super(block, new Properties().rarity(type.rarity()));
        this.type = type;
    }

    DeviceType type() {
        return type;
    }

    static boolean isUplink(NetworkNode target) {
        return target.type().family == DeviceType.Family.ROUTER || target.type().visibleBeacon();
    }

    boolean acceptsUplink(NetworkNode target) {
        return isUplink(target) && (type.family != DeviceType.Family.TICKER || target.type().family == DeviceType.Family.ROUTER);
    }

    static UUID binding(ItemStack stack) {
        return NetworkNode.Settings.uuid(NodeAccess.itemData(stack), BOUND_ID);
    }

    static NetworkPackets.RouterPreview rememberedPreview(ItemStack stack, UUID target) {
        CompoundTag snapshot = NodeAccess.itemData(stack).getCompound(BOUND_PREVIEW);
        ResourceLocation dimension = ResourceLocation.tryParse(snapshot.getString("Dimension"));
        double width = snapshot.getDouble("Width");
        Vec3 center = new Vec3(snapshot.getDouble("X"), snapshot.getDouble("Y"), snapshot.getDouble("Z"));
        if (dimension == null || !snapshot.contains("Dimension", Tag.TAG_STRING) || !(width > 0)
                || !Double.isFinite(center.x) || !Double.isFinite(center.y) || !Double.isFinite(center.z)) {
            return null;
        }
        return new NetworkPackets.RouterPreview(target, dimension, center, width, false, snapshot.getBoolean("Beacon"));
    }

    private static CompoundTag snapshotOf(NetworkPackets.RouterPreview preview) {
        CompoundTag snapshot = new CompoundTag();
        snapshot.putString("Dimension", preview.dimension().toString());
        snapshot.putDouble("Width", preview.width());
        snapshot.putDouble("X", preview.center().x);
        snapshot.putDouble("Y", preview.center().y);
        snapshot.putDouble("Z", preview.center().z);
        snapshot.putBoolean("Beacon", preview.beacon());
        return snapshot;
    }

    private static NetworkPackets.RouterPreview livePreview(NetworkWorld world, NetworkNode target) {
        return new NetworkPackets.RouterPreview(target.id(), target.level().dimension().location(), world.position(target),
                target.type().range, target.online(), target.type().family == DeviceType.Family.BEACON);
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        if (!(entity instanceof ServerPlayer player)
                || level.getGameTime() % 8 != 0 || player.isSpectator()) {
            return;
        }
        ItemStack held = player.getMainHandItem().getItem() instanceof RouterItem
                ? player.getMainHandItem() : player.getOffhandItem();
        if (held != stack) {
            return;
        }
        var bound = binding(stack);
        if (bound == null || !NetworkRegistry.hasChannel(player.connection, NetworkPackets.RouterPreview.TYPE.id())) {
            return;
        }
        ServerLevel worldLevel = player.serverLevel();
        NetworkWorld world = NetworkWorld.get(worldLevel);
        NetworkNode target = world.node(bound);
        boolean hasSnapshot = NodeAccess.itemData(stack).getCompound(BOUND_PREVIEW).contains("Beacon", Tag.TAG_BYTE);
        if (target != null && target.level() == worldLevel && acceptsUplink(target) && target.settings().accessible(player.getUUID())) {
            var preview = livePreview(world, target);
            if (!hasSnapshot || rememberedPreview(stack, bound) == null) {
                CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.put(BOUND_PREVIEW, snapshotOf(preview)));
            }
            PacketDistributor.sendToPlayer(player, preview);
        } else if (type.family == DeviceType.Family.ROUTER && target == null && !hasSnapshot) {
            var beacon = world.knownBeacons().get(bound);
            var dimension = worldLevel.dimension().location();
            if (beacon != null && beacon.type() != null && beacon.type().visibleBeacon()
                    && beacon.dimension().equals(dimension.toString())) {
                var preview = new NetworkPackets.RouterPreview(bound, dimension, beacon.position(), beacon.type().range, false, true);
                CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.put(BOUND_PREVIEW, snapshotOf(preview)));
            }
        }
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext context) {
        var player = context.getPlayer();
        if (player == null || !(context.getLevel().getBlockEntity(context.getClickedPos()) instanceof NetworkNode target)
                || !acceptsUplink(target)) {
            return InteractionResult.PASS;
        }
        if (context.getLevel() instanceof ServerLevel level) {
            if (!target.settings().accessible(player.getUUID())) {
                return InteractionResult.FAIL;
            }
            var preview = livePreview(NetworkWorld.get(level), target);
            CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
                tag.putUUID(BOUND_ID, target.id());
                tag.put(BOUND_PREVIEW, snapshotOf(preview));
            });
            Component message = Component.translatable("logistics.router.bound");
            if (type.family == DeviceType.Family.TICKER) {
                double range = preview.width();
                var extent = Double.isFinite(range) ? Component.translatable("logistics.gui.coverage_rect", (int) range, (int) range, (int) range)
                        : Component.translatable("logistics.tooltip.router_range_unlimited");
                message = Component.translatable("logistics.ticker.bound_range", extent);
            }
            player.displayClientMessage(message, true);
        }
        return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (binding(stack) == null || getPlayerPOVHitResult(level, player, ClipContext.Fluid.NONE).getType() != HitResult.Type.MISS) {
            return InteractionResultHolder.pass(stack);
        }
        if (!level.isClientSide) {
            CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
                tag.remove(BOUND_ID);
                tag.remove(BOUND_PREVIEW);
            });
            player.displayClientMessage(Component.translatable("logistics.router.unbound"), true);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }
}
