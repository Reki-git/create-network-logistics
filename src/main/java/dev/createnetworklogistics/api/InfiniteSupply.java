package dev.createnetworklogistics.api;

import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.capabilities.BlockCapability;

/**
 * Optional metadata for the item and fluid handlers exposed on the same block face.
 * A true result means successful extraction does not deplete the configured resource.
 */
public interface InfiniteSupply {
    BlockCapability<InfiniteSupply, Direction> BLOCK = BlockCapability.createSided(
            ResourceLocation.fromNamespaceAndPath("create_network_logistics", "infinite_supply"), InfiniteSupply.class);

    default boolean itemSlot(int slot) { return false; }

    default boolean fluidTank(int tank) { return false; }
}
