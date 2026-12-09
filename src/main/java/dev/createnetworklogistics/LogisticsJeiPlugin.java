package dev.createnetworklogistics;

import java.util.List;
import java.util.Optional;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.gui.handlers.IGhostIngredientHandler;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.fluids.FluidStack;

@JeiPlugin
public final class LogisticsJeiPlugin implements IModPlugin {
    @Override public ResourceLocation getPluginUid() { return NetworkContent.id("jei"); }

    @Override
    public void onRuntimeAvailable(IJeiRuntime runtime) {
        var filter = runtime.getIngredientFilter();
        TerminalScreen.jeiSearch(filter::getFilterText, filter::setFilterText);
    }

    @Override
    public void onRuntimeUnavailable() {
        TerminalScreen.jeiSearch(() -> null, value -> {});
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGhostIngredientHandler(StorageDriveScreen.class, new IGhostIngredientHandler<>() {
            @Override
            public <I> List<Target<I>> getTargetsTyped(StorageDriveScreen screen, ITypedIngredient<I> ingredient,
                                                       boolean doStart) {
                if (!screen.acceptsSample() || !(ingredient.getIngredient() instanceof ItemStack
                        || ingredient.getIngredient() instanceof FluidStack)) {
                    return List.of();
                }
                return List.of(new Target<>() {
                    @Override public net.minecraft.client.renderer.Rect2i getArea() { return screen.sampleArea(); }
                    @Override public void accept(I value) {
                        if (value instanceof ItemStack item) {
                            screen.selectSample(item, FluidStack.EMPTY);
                        } else if (value instanceof FluidStack fluid) {
                            screen.selectSample(ItemStack.EMPTY, fluid);
                        }
                    }
                });
            }

            @Override public void onComplete() {}
        });
    }

    @Override
    public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
        registration.addRecipeTransferHandler(new IRecipeTransferHandler<NetworkMenu, RecipeHolder<CraftingRecipe>>() {
            @Override public Class<NetworkMenu> getContainerClass() { return NetworkMenu.class; }
            @Override public Optional<MenuType<NetworkMenu>> getMenuType() { return Optional.of(NetworkContent.MENU.get()); }
            @Override public RecipeType<RecipeHolder<CraftingRecipe>> getRecipeType() { return RecipeTypes.CRAFTING; }

            @Override
            public IRecipeTransferError transferRecipe(NetworkMenu menu, RecipeHolder<CraftingRecipe> recipe,
                    IRecipeSlotsView slots, Player player, boolean maxTransfer, boolean doTransfer) {
                if (menu.mode != NetworkMenu.Mode.CRAFTING) {
                    return registration.getTransferHelper().createUserErrorWithTooltip(Component.translatable("logistics.jei.requires_crafting"));
                }
                if (doTransfer) {
                    PacketDistributor.sendToServer(new NetworkPackets.Command(menu.containerId, NetworkMenu.FILL_RECIPE,
                            maxTransfer ? 1 : 0, menu.clientView.getInt("Revision"), recipe.id().toString()));
                }
                return null;
            }
        }, RecipeTypes.CRAFTING);
    }
}
