package dev.createnetworklogistics;

import com.mojang.logging.LogUtils;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.IFluidTank;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

final class FluidLogisticsSupport {
    private static final ResourceLocation PACKAGER = ResourceLocation.fromNamespaceAndPath("fluidlogistics", "fluid_packager");
    private static final ResourceLocation INFINITE_TANK = ResourceLocation.fromNamespaceAndPath("fluidlogistics", "infinite_fluid_tank");

    static boolean isPackager(BlockState state) {
        return PACKAGER.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    static boolean isInfiniteTank(BlockState state) {
        return INFINITE_TANK.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    private static final class SourceCheck {
        static Method method = find();

        private static Method find() {
            if (!ModList.get().isLoaded("fluidlogistics")) {
                return null;
            }
            try {
                return Class.forName("com.yision.fluidlogistics.content.fluids.infiniteFluidTank.InfiniteFluidHandlerHelper")
                        .getMethod("isInfiniteSource", IFluidHandler.class, FluidStack.class);
            } catch (ReflectiveOperationException | LinkageError error) {
                LogUtils.getLogger().warn("Could not initialize Create FluidLogistics infinite source detection", error);
                return null;
            }
        }
    }

    static boolean isInfinite(IFluidHandler handler, FluidStack fluid) {
        // The addon also uses this check for tanks whose supply depends on the configured fluid.
        if (!handler.getClass().getName().startsWith("com.yision.fluidlogistics.") || SourceCheck.method == null) {
            return false;
        }
        try {
            return (boolean) SourceCheck.method.invoke(null, handler, fluid);
        } catch (ReflectiveOperationException | LinkageError error) {
            SourceCheck.method = null;
            LogUtils.getLogger().warn("Could not read a Create FluidLogistics infinite source", error);
            return false;
        }
    }

    private static final class SharedTank {
        static final Method setter = find();

        private static Method find() {
            if (!ModList.get().isLoaded("fluidlogistics")) {
                return null;
            }
            try {
                return Class.forName("com.yision.fluidlogistics.content.fluids.multiFluidTank.SmartMultiFluidTank")
                        .getMethod("setFluid", int.class, FluidStack.class);
            } catch (ReflectiveOperationException | LinkageError error) {
                LogUtils.getLogger().warn("Could not initialize Create FluidLogistics multi-tank support", error);
                return null;
            }
        }
    }

    static IFluidTank sharedTank(IFluidHandler handler) {
        return handler instanceof IFluidTank tank && SharedTank.setter != null
                && SharedTank.setter.getDeclaringClass().isInstance(handler) ? tank : null;
    }

    static BiConsumer<Integer, FluidStack> sharedTankWriter(IFluidHandler handler) {
        return (index, stack) -> {
            try {
                SharedTank.setter.invoke(handler, index, stack);
            } catch (IllegalAccessException | InvocationTargetException error) {
                throw new IllegalStateException("Could not update Create FluidLogistics tank", error);
            }
        };
    }

    private FluidLogisticsSupport() {}
}
