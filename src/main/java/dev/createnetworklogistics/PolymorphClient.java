package dev.createnetworklogistics;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.neoforged.fml.ModList;

final class PolymorphClient {
    static void register() {
        if (!ModList.get().isLoaded("polymorph")) {
            return;
        }
        try {
            String prefix = PolymorphSupport.API + "client.";
            Class<?> widgets = Class.forName(prefix + "PolymorphWidgets");
            Class<?> factory = Class.forName(prefix + "PolymorphWidgets$IRecipesWidgetFactory");
            Constructor<?> widget = Class.forName(prefix + "widgets.PlayerRecipesWidget")
                    .getConstructor(AbstractContainerScreen.class, Slot.class);
            Object bridge = Proxy.newProxyInstance(factory.getClassLoader(), new Class<?>[]{factory}, (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> "Network crafting terminal recipe widget";
                    };
                }
                if (args[0] instanceof TerminalScreen screen && screen.getMenu().mode == NetworkMenu.Mode.CRAFTING) {
                    return widget.newInstance(screen, screen.getMenu().slots.getLast());
                }
                return null;
            });
            widgets.getMethod("registerWidget", factory).invoke(widgets.getMethod("getInstance").invoke(null), bridge);
        } catch (ReflectiveOperationException | LinkageError error) {
            LogUtils.getLogger().warn("Could not register Polymorph's recipe picker for the network crafting terminal", error);
        }
    }

    private PolymorphClient() {}
}
