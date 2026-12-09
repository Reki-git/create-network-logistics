package dev.createnetworklogistics;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.util.Optional;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

final class PolymorphSupport {
    static final String API = "com.illusivesoulworks.polymorph.api.";
    private static Method findRecipe;
    private static Object manager;
    private static boolean initialized;

    @SuppressWarnings("unchecked")
    static Optional<RecipeHolder<CraftingRecipe>> recipe(NetworkMenu menu, ServerPlayer player, CraftingInput input) {
        if (!initialized) {
            initialized = true;
            if (ModList.get().isLoaded("polymorph")) {
                try {
                    Class<?> api = Class.forName(API + "PolymorphApi");
                    Object instance = api.getMethod("getInstance").invoke(null);
                    manager = api.getMethod("getRecipeManager").invoke(instance);
                    findRecipe = Class.forName(API + "common.base.IPolymorphRecipeManager").getMethod("getPlayerRecipe",
                            AbstractContainerMenu.class, RecipeType.class, RecipeInput.class, Level.class, Player.class);
                } catch (ReflectiveOperationException | LinkageError error) {
                    LogUtils.getLogger().warn("Could not initialize Polymorph's crafting integration", error);
                }
            }
        }
        if (findRecipe != null) {
            try {
                return (Optional<RecipeHolder<CraftingRecipe>>) findRecipe.invoke(manager, menu, RecipeType.CRAFTING, input,
                        player.serverLevel(), player);
            } catch (ReflectiveOperationException | LinkageError error) {
                findRecipe = null;
                LogUtils.getLogger().warn("Could not use Polymorph's crafting selection", error);
            }
        }
        return player.serverLevel().getRecipeManager().getRecipeFor(RecipeType.CRAFTING, input, player.serverLevel());
    }

    private PolymorphSupport() {}
}
