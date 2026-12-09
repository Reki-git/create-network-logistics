package dev.createnetworklogistics.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.createnetworklogistics.BeaconMapClient;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandRenderer.class)
abstract class HeldBeaconMapMixin {
    @Shadow private ItemStack offHandItem;

    @Inject(method = "renderMap", at = @At("RETURN"))
    private void logistics$drawBeaconMap(PoseStack pose, MultiBufferSource buffers, int packedLight, ItemStack item,
                                         CallbackInfo callback) {
        var hand = item == offHandItem ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        BeaconMapClient.renderHeld(pose, buffers, packedLight, item, hand);
    }
}
