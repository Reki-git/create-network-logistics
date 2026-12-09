package dev.createnetworklogistics;

import com.simibubi.create.content.logistics.packager.PackagerBlock;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

final class NodeAccess {
    static InteractionResult open(Level level, BlockPos pos, Player player) {
        if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof NetworkNode node) {
            NetworkMenu.open(serverPlayer, node);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    static boolean storageConnector(ItemStack stack) {
        return stack.getItem() instanceof BlockItem item
                && (item.getBlock() instanceof ConnectedStorageBlock || item.getBlock() instanceof StorageDriveBlock);
    }

    static void prioritizeDevicePlacement(PlayerInteractEvent.RightClickBlock event) {
        ItemStack held = event.getItemStack();
        if (storageConnector(held)) {
            event.setUseBlock(TriState.FALSE);
        } else if (held.is(NetworkContent.block(DeviceType.NETWORK_TICKER).asItem())) {
            var level = event.getLevel();
            var position = event.getPos();
            if (level.getBlockState(position).getBlock() instanceof PackagerBlock
                    || level.getBlockEntity(position) instanceof Container
                    || TickerPackages.inventoryAt(level, position, event.getFace()) != null
                    || TickerPackages.inventoryAt(level, position, null) != null) {
                event.setUseBlock(TriState.FALSE);
            }
        }
    }

    static void placed(Level level, BlockPos pos, LivingEntity placer, ItemStack stack) {
        if (level instanceof ServerLevel serverLevel && level.getBlockEntity(pos) instanceof NetworkNode node) {
            NetworkWorld world = NetworkWorld.get(serverLevel);
            node.settings().owner = placer == null ? null : placer.getUUID();
            if (placer instanceof Player player
                    && (node.type().family == DeviceType.Family.SERVER || node.type().family == DeviceType.Family.ROUTER
                    || node.type().family == DeviceType.Family.BEACON)) {
                node.settings().whitelist.put(player.getUUID(), player.getGameProfile().getName());
            }
            if (node.type().family != DeviceType.Family.BUS && node.type().family != DeviceType.Family.ACCESS) {
                world.track(node);
            }
            if (node.type().family == DeviceType.Family.ROUTER || node.type().family == DeviceType.Family.TICKER) {
                UUID targetId = RouterItem.binding(stack);
                NetworkNode target = targetId == null ? null : world.node(targetId);
                node.settings().router = null;
                if (target != null && target.settings().accessible(node.settings().owner)
                        && (node.type().family == DeviceType.Family.ROUTER ? Routes.canBind(world, node, target)
                        : Routes.tickerCanUseRouter(node, target))) {
                    node.settings().router = targetId;
                } else if (targetId != null && placer instanceof Player player) {
                    player.displayClientMessage(Component.translatable(node.type().family == DeviceType.Family.TICKER
                            ? "logistics.ticker.out_of_range" : "logistics.router.out_of_range"), true);
                }
            }
            node.changed();
            world.invalidateStorage();
        }
    }

    static void removed(Level level, BlockPos pos, boolean moving) {
        if (level instanceof ServerLevel serverLevel && level.getBlockEntity(pos) instanceof NetworkNode node) {
            NetworkWorld.get(serverLevel).remove(node, moving);
        }
    }

    static CompoundTag itemData(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    static UUID portableId(ItemStack stack) {
        UUID id = NetworkNode.Settings.uuid(itemData(stack), "LogisticsTerminal");
        if (id != null) {
            return id;
        }
        UUID created = UUID.randomUUID();
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putUUID("LogisticsTerminal", created));
        return created;
    }

    private NodeAccess() {}
}
