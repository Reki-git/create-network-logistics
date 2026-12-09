package dev.createnetworklogistics.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.simibubi.create.content.logistics.packager.InventorySummary;
import com.simibubi.create.content.logistics.packager.PackagerBlockEntity;
import com.simibubi.create.content.logistics.packager.PackagingRequest;
import com.simibubi.create.foundation.blockEntity.behaviour.inventory.InvManipulationBehaviour;
import dev.createnetworklogistics.StorageItemAccess;
import java.util.List;
import net.neoforged.neoforge.items.IItemHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = PackagerBlockEntity.class, remap = false)
abstract class PackagerBlockEntityMixin {
    @WrapOperation(method = "getAvailableItems", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/items/IItemHandler;getSlots()I"))
    private int logistics$networkStock(IItemHandler inventory, Operation<Integer> original, @Local InventorySummary summary) {
        if (inventory instanceof StorageItemAccess storage) {
            storage.addToCreateSummary(summary);
            return 0;
        }
        return original.call(inventory);
    }

    @WrapOperation(method = "attemptToSend", at = @At(value = "INVOKE",
            target = "Lcom/simibubi/create/foundation/blockEntity/behaviour/inventory/InvManipulationBehaviour;getInventory()Ljava/lang/Object;"))
    private Object logistics$packingInventory(InvManipulationBehaviour behaviour, Operation<Object> original,
                                               @Local(argsOnly = true) List<PackagingRequest> requests) {
        Object inventory = original.call(behaviour);
        return inventory instanceof StorageItemAccess storage ? storage.forPacking(requests == null) : inventory;
    }
}
