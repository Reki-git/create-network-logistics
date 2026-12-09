package dev.createnetworklogistics;

import com.simibubi.create.api.stress.BlockStressValues;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class NetworkContent {
    private static final String MOD_ID = CreateNetworkLogistics.MOD_ID;
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MOD_ID);
    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, MOD_ID);
    private static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);
    private static final Map<DeviceType, DeferredBlock<Block>> DEVICES = new EnumMap<>(DeviceType.class);
    static final DeferredBlock<StorageDriveBlock> STORAGE_DRIVE = BLOCKS.register("overlimit_storage_drive",
            () -> new StorageDriveBlock(BlockBehaviour.Properties.of().strength(8, 6)
                    .sound(SoundType.METAL).requiresCorrectToolForDrops()));
    static final DeferredItem<BeaconMapItem> BEACON_MAP;

    static {
        for (DeviceType type : DeviceType.values()) {
            DeferredBlock<Block> block = BLOCKS.register(type.id, () -> {
                var properties = BlockBehaviour.Properties.of().strength(type.requiresDiamondPickaxe() ? 8 : 2, 6).sound(SoundType.METAL)
                        .requiresCorrectToolForDrops();
                if (type.family == DeviceType.Family.BEACON) {
                    properties.noOcclusion().lightLevel(state -> state.getValue(PoweredDeviceBlock.ACTIVE) ? 15 : 0);
                }
                return switch (type.family) {
                    case SERVER -> new ServerBlock(type, properties);
                    case ROUTER -> new RouterBlock(type, properties);
                    case ACCESS -> new AccessInterfaceBlock(type, properties);
                    case BUS -> new StorageBusBlock(type, properties);
                    case TERMINAL, TICKER -> new DeskDeviceBlock(type, properties);
                    default -> type.powered() ? new PoweredDeviceBlock(type, properties) : new DeviceBlock(type, properties);
                };
            });
            DEVICES.put(type, block);
            if (type.family == DeviceType.Family.ROUTER || type.family == DeviceType.Family.TICKER) {
                ITEMS.register(type.id, () -> new RouterItem(block.get(), type));
            } else {
                ITEMS.registerSimpleBlockItem(block, new Item.Properties().rarity(type.rarity()));
            }
        }
        BLOCKS.addAlias(id("creative_router"), id("dimensional_router"));
        ITEMS.addAlias(id("creative_router"), id("dimensional_router"));
        ITEMS.registerSimpleBlockItem(STORAGE_DRIVE, new Item.Properties());
        ITEMS.register("portable_network_terminal", () -> new PortableDeviceItem(NetworkMenu.Mode.TERMINAL));
        ITEMS.register("portable_crafting_network_terminal", () -> new PortableDeviceItem(NetworkMenu.Mode.CRAFTING));
        BEACON_MAP = ITEMS.register("beacon_map", BeaconMapItem::new);
        var incompleteAssembly = ITEMS.register("incomplete_assembly", NetworkAssemblyItem::new);
        TABS.register("main", () -> CreativeModeTab.builder()
                .title(Component.translatable("itemGroup.create_network_logistics"))
                .icon(() -> block(DeviceType.COPPER_SERVER).asItem().getDefaultInstance())
                .displayItems((parameters, output) -> ITEMS.getEntries().stream()
                        .filter(item -> item != incompleteAssembly).forEach(item -> output.accept(item.get())))
                .build());
    }

    static final DeferredHolder<BlockEntityType<?>, BlockEntityType<PoweredNode>> POWERED =
            ENTITIES.register("powered_device", () -> BlockEntityType.Builder.of(PoweredNode::new, blocks(true)).build(null));
    static final DeferredHolder<BlockEntityType<?>, BlockEntityType<PassiveNode>> PASSIVE =
            ENTITIES.register("passive_device", () -> BlockEntityType.Builder.of(PassiveNode::new, blocks(false)).build(null));
    static final DeferredHolder<BlockEntityType<?>, BlockEntityType<StorageDrive>> DRIVE_ENTITY =
            ENTITIES.register("overlimit_storage_drive",
                    () -> BlockEntityType.Builder.of(StorageDrive::new, STORAGE_DRIVE.get()).build(null));
    static final DeferredHolder<MenuType<?>, MenuType<NetworkMenu>> MENU =
            MENUS.register("network", () -> IMenuTypeExtension.create(NetworkMenu::new));
    static final DeferredHolder<MenuType<?>, MenuType<BeaconMapMenu>> BEACON_MAP_MENU =
            MENUS.register("beacon_map", () -> IMenuTypeExtension.create(BeaconMapMenu::new));
    static final DeferredHolder<MenuType<?>, MenuType<StorageDriveMenu>> DRIVE_MENU =
            MENUS.register("overlimit_storage_drive", () -> IMenuTypeExtension.create(StorageDriveMenu::new));

    static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }

    static Block block(DeviceType type) {
        return DEVICES.get(type).get();
    }

    private static Block[] blocks(boolean powered) {
        return Arrays.stream(DeviceType.values()).filter(type -> type.powered() == powered)
                .map(NetworkContent::block).toArray(Block[]::new);
    }

    static void register(IEventBus bus) {
        BLOCKS.register(bus);
        ITEMS.register(bus);
        ENTITIES.register(bus);
        MENUS.register(bus);
        TABS.register(bus);
        bus.addListener(NetworkContent::setup);
        bus.addListener(NetworkContent::registerCapabilities);
    }

    private static void setup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            for (DeviceType type : DeviceType.values()) {
                if (type.powered()) {
                    BlockStressValues.IMPACTS.register(block(type), () -> type.stress);
                }
            }
        });
    }

    private static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, POWERED.get(), PoweredNode::packagerInventory);
        event.registerBlockEntity(Capabilities.FluidHandler.BLOCK, POWERED.get(), PoweredNode::packagerFluidInventory);
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, PASSIVE.get(), PassiveNode::itemHandler);
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, DRIVE_ENTITY.get(), StorageDrive::automationItems);
        event.registerBlockEntity(Capabilities.FluidHandler.BLOCK, DRIVE_ENTITY.get(), StorageDrive::automationFluids);
    }

    private NetworkContent() {}
}
