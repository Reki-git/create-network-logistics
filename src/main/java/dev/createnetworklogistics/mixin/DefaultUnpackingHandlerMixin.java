package dev.createnetworklogistics.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.simibubi.create.content.logistics.stockTicker.PackageOrderWithCrafts;
import com.simibubi.create.impl.unpacking.DefaultUnpackingHandler;
import dev.createnetworklogistics.StorageItemAccess;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = DefaultUnpackingHandler.class, remap = false)
abstract class DefaultUnpackingHandlerMixin {
    @WrapMethod(method = "unpack")
    private boolean logistics$unpackIntoStorageNetwork(Level level, BlockPos pos, BlockState state, Direction side,
                                                    List<ItemStack> items, PackageOrderWithCrafts order,
                                                    boolean simulate, Operation<Boolean> original) {
        if (level.getBlockEntity(pos) != null
                && level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side) instanceof StorageItemAccess storage) {
            return storage.unpack(items, simulate);
        }
        return original.call(level, pos, state, side, items, order, simulate);
    }
}
