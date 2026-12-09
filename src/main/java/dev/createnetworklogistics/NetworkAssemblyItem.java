package dev.createnetworklogistics;

import com.simibubi.create.AllDataComponents;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyItem;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe.SequencedAssembly;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;

final class NetworkAssemblyItem extends SequencedAssemblyItem {
    NetworkAssemblyItem() {
        super(new Properties());
    }

    @Override
    public void verifyComponentsAfterLoad(ItemStack stack) {
        var assembly = stack.get(AllDataComponents.SEQUENCED_ASSEMBLY);
        if (assembly == null || !assembly.id().getNamespace().equals(CreateNetworkLogistics.MOD_ID)) {
            return;
        }
        String recipe = assembly.id().getPath();
        var previousModel = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        boolean oldNetherCompound = recipe.equals("nether_star_assembly") && (previousModel == null || previousModel.value() < 9);
        if (previousModel != null && !oldNetherCompound) {
            return;
        }
        int model = switch (recipe) {
            case "brass_router" -> 1;
            case "beacon_router" -> 2;
            case "server_storage_bus_assembly" -> 4;
            case "crafting_network_terminal" -> 5;
            case "portable_crafting_network_terminal" -> 6;
            case "transmitter_assembly" -> 7;
            case "nether_star_assembly" -> 9;
            case "dimensional_router" -> 10;
            case "overlimit_storage_drive" -> 11;
            default -> 0;
        };
        if (model == 0) {
            return;
        }
        if (oldNetherCompound || recipe.equals("crafting_network_terminal") || recipe.equals("portable_crafting_network_terminal")) {
            stack.set(AllDataComponents.SEQUENCED_ASSEMBLY, new SequencedAssembly(assembly.id(), 0, 0));
        }
        stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(model));
        String part = recipe.endsWith("_assembly") ? recipe.substring(0, recipe.length() - "_assembly".length()) : recipe;
        stack.set(DataComponents.ITEM_NAME,
                Component.translatable("item.create_network_logistics.incomplete_" + part));
    }
}
