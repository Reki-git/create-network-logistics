package dev.createnetworklogistics;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotResult;

final class CurioTerminalAccess {
    static void openEquipped(ServerPlayer player) {
        var equipped = CuriosApi.getCuriosInventory(player).flatMap(inventory -> inventory
                .findFirstCurio(stack -> matches(stack, NetworkMenu.Mode.CRAFTING))
                .or(() -> inventory.findFirstCurio(stack -> matches(stack, NetworkMenu.Mode.TERMINAL))));
        if (equipped.isEmpty()) {
            player.displayClientMessage(Component.translatable("logistics.gui.no_equipped_terminal"), true);
            return;
        }
        var slot = equipped.get().slotContext();
        NetworkMenu.openPortable(player, () -> CuriosApi.getCuriosInventory(player)
                .flatMap(inventory -> inventory.findCurio(slot.identifier(), slot.index()))
                .map(SlotResult::stack).orElse(ItemStack.EMPTY));
    }

    private static boolean matches(ItemStack stack, NetworkMenu.Mode mode) {
        return stack.getItem() instanceof PortableDeviceItem item && item.mode == mode;
    }

    private CurioTerminalAccess() {}
}
