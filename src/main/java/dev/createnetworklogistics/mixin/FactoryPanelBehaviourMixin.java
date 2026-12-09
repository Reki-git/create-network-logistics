package dev.createnetworklogistics.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.factoryBoard.FactoryPanelBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = FactoryPanelBehaviour.class, remap = false)
abstract class FactoryPanelBehaviourMixin {
    // Create 6.0.10's FactoryPanelBehaviour#createBoard uses 100 for both target units.
    @Unique private static final int logistics$DISPLAY_LIMIT = 100;

    @WrapOperation(method = "getCountLabelForValueBox", at = @At(value = "INVOKE",
            target = "Lcom/simibubi/create/content/logistics/factoryBoard/FactoryPanelBehaviour;getLevelInStorage()I"))
    private int logistics$capFiniteDisplay(FactoryPanelBehaviour panel, Operation<Integer> original) {
        int stock = original.call(panel);
        if (stock >= BigItemStack.INF) {
            return stock;
        }
        int itemsPerUnit = panel.upTo ? 1 : panel.getFilter().getMaxStackSize();
        return Math.min(stock, logistics$DISPLAY_LIMIT * itemsPerUnit);
    }
}
