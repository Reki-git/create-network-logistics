package dev.createnetworklogistics;

import com.mojang.blaze3d.platform.InputConstants;
import com.simibubi.create.AllPartialModels;
import com.simibubi.create.content.kinetics.base.KineticBlockEntityRenderer;
import com.simibubi.create.foundation.item.KineticStats;
import com.simibubi.create.foundation.item.TooltipModifier;
import java.text.NumberFormat;
import java.util.List;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FastColor;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.MapItemColor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = CreateNetworkLogistics.MOD_ID, value = Dist.CLIENT)
final class NetworkClient {
    private static final KeyMapping OPEN_CURIO_TERMINAL = new KeyMapping("key.create_network_logistics.open_curio_terminal",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, "key.categories.create_network_logistics");

    @SubscribeEvent
    static void registerKeys(RegisterKeyMappingsEvent event) {
        if (ModList.get().isLoaded("curios")) {
            event.register(OPEN_CURIO_TERMINAL);
        }
    }

    @SubscribeEvent
    static void handleKeys(ClientTickEvent.Post event) {
        boolean pressed = false;
        while (OPEN_CURIO_TERMINAL.consumeClick()) {
            pressed = true;
        }
        if (pressed) {
            Minecraft client = Minecraft.getInstance();
            var connection = client.getConnection();
            if (client.screen == null && client.player != null && connection != null
                    && NetworkRegistry.hasChannel(connection, NetworkPackets.OpenCurioTerminal.TYPE.id())) {
                PacketDistributor.sendToServer(new NetworkPackets.OpenCurioTerminal());
            }
        }
    }

    @SubscribeEvent
    static void tickPreviews(ClientTickEvent.Post event) {
        RouterPlacementPreview.tick(Minecraft.getInstance());
        BeaconMapClient.tickHeld(Minecraft.getInstance());
    }

    @SubscribeEvent
    static void renderRouterPreview(RenderGuiEvent.Post event) {
        RouterPlacementPreview.renderOverview(Minecraft.getInstance(), event.getGuiGraphics());
    }

    @SubscribeEvent
    static void setupClient(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            for (DeviceType type : DeviceType.values()) {
                if (type.powered()) {
                    var block = NetworkContent.block(type);
                    TooltipModifier.REGISTRY.register(block.asItem(), new KineticStats(block));
                }
            }
        });
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    static void addDeviceTooltip(ItemTooltipEvent event) {
        if (event.getItemStack().getItem() instanceof BeaconMapItem) {
            if (Screen.hasShiftDown()) {
                event.getToolTip().add(details("beacon_map_placement", emphasis("signal_coverage", ChatFormatting.AQUA)));
                event.getToolTip().add(details("beacon_map_controls", emphasis("right_click", ChatFormatting.GOLD),
                        emphasis("sneak_right_click", ChatFormatting.GOLD)));
            } else {
                addKeyHint(event.getToolTip(), "hold_shift", "Shift");
            }
            return;
        }
        boolean portable = event.getItemStack().getItem() instanceof PortableDeviceItem;
        DeviceType type = portable ? DeviceType.NETWORK_TERMINAL : null;
        if (event.getItemStack().getItem() instanceof BlockItem item) {
            if (item.getBlock() instanceof PoweredDeviceBlock device) {
                type = device.type;
            } else if (item.getBlock() instanceof ConnectedStorageBlock device) {
                type = device.type;
            } else if (item.getBlock() instanceof StorageDriveBlock) {
                addDriveTooltip(event);
                return;
            } else if (item.getBlock() instanceof DeskDeviceBlock device) {
                type = device.type;
            }
        }
        if (type == null) {
            return;
        }
        if (!Screen.hasShiftDown()) {
            addKeyHint(event.getToolTip(), "hold_shift", "Shift");
            return;
        }
        var tooltip = event.getToolTip();
        switch (type.family) {
            case SERVER -> {
                if (type.items) {
                    tooltip.add(details("server_items", emphasis("items", ChatFormatting.GREEN),
                            emphasis("batch_groups", ChatFormatting.GOLD, type.capacity)));
                }
                if (type.fluids) {
                    tooltip.add(details("server_fluids", emphasis("fluids", ChatFormatting.AQUA)));
                }
                tooltip.add(details("server_direct_io", emphasis("packager", ChatFormatting.GREEN),
                        emphasis("no_direct_io", ChatFormatting.RED)));
                tooltip.add(details("server_stock_link", emphasis("stock_link", ChatFormatting.AQUA)));
                tooltip.add(details("server_network_speed", emphasis("routers_on_route", ChatFormatting.AQUA)));
                tooltip.add(details("server_unloaded", emphasis("last_saved_stock", ChatFormatting.YELLOW)));
                tooltip.add(details("server_unloaded_transfer", emphasis("server_running", ChatFormatting.GREEN)));
            }
            case ROUTER -> {
                tooltip.add(Double.isInfinite(type.range) ? emphasis("router_range_unlimited", ChatFormatting.AQUA)
                        : details("router_range", (int) type.range));
                tooltip.add(details("router_bind", emphasis("right_click", ChatFormatting.GOLD)));
                tooltip.add(details("router_unbind", emphasis("right_click_air", ChatFormatting.GOLD)));
                tooltip.add(details("router_preview", emphasis("sneak_aim", ChatFormatting.GOLD)));
                tooltip.add(details("router_direct_range", emphasis("mutual_coverage", ChatFormatting.AQUA)));
                tooltip.add(details("router_beacon_bridge", emphasis("same_beacon_network", ChatFormatting.AQUA)));
                tooltip.add(details("router_terminal_range", emphasis("router_access_range", ChatFormatting.AQUA)));
                tooltip.add(details("router_push_speed", emphasis("push_speed", ChatFormatting.AQUA),
                        emphasis("half_speed", ChatFormatting.GOLD, PoweredNode.MINIMUM_RPM),
                        emphasis("full_speed", ChatFormatting.GREEN, PoweredNode.FULL_SPEED_RPM)));
                tooltip.add(details("router_full_rate", emphasis("groups_per_tick", ChatFormatting.GREEN, type.capacity)));
                tooltip.add(details("router_group", emphasis("stack", ChatFormatting.GOLD),
                        emphasis("bucket", ChatFormatting.AQUA), emphasis("one_package", ChatFormatting.GREEN)));
            }
            case BEACON -> {
                if (type == DeviceType.CREATIVE_BEACON) {
                    tooltip.add(details("beacon_creative", emphasis("all_networks", ChatFormatting.LIGHT_PURPLE)));
                } else if (type == DeviceType.NETHERITE_MECHANICAL_BEACON) {
                    tooltip.add(details("beacon_global", emphasis("all_dimensions", ChatFormatting.LIGHT_PURPLE),
                            emphasis("dimension_beacons", ChatFormatting.AQUA)));
                } else {
                    tooltip.add(details("beacon_range", (int) type.range, emphasis("unlimited_height", ChatFormatting.AQUA)));
                    if (type == DeviceType.DIMENSIONAL_BEACON) {
                        tooltip.add(details("beacon_dimensional", emphasis("other_dimensions", ChatFormatting.LIGHT_PURPLE)));
                    }
                    tooltip.add(details("mutual_range", emphasis("mutual_coverage", ChatFormatting.AQUA)));
                }
                if (type.mergesBeaconNetworks()) {
                    tooltip.add(emphasis("beacon_global_unlisted", ChatFormatting.YELLOW));
                }
                tooltip.add(details("beacon_signal_speed", emphasis("relays_signals", ChatFormatting.AQUA)));
            }
            case TERMINAL -> {
                if (portable) {
                    tooltip.add(emphasis("portable_terminal", ChatFormatting.GREEN));
                }
                tooltip.add(details("terminal_network", emphasis("same_network_servers", ChatFormatting.AQUA)));
            }
            case TICKER -> {
                tooltip.add(details("ticker_network", emphasis("send_receive_packages", ChatFormatting.GREEN)));
                tooltip.add(details("ticker_bind", emphasis("right_click", ChatFormatting.GOLD),
                        emphasis("right_click_air", ChatFormatting.GOLD)));
                tooltip.add(details("ticker_speed", emphasis("one_package_per_tick", ChatFormatting.GREEN)));
            }
            case BUS -> {
                tooltip.add(details("bus_connect", emphasis("storage_network", ChatFormatting.AQUA)));
                tooltip.add(details("bus_filter", emphasis("item_filter", ChatFormatting.GOLD)));
                tooltip.add(details("bus_exclusions", emphasis("bus_excluded_devices", ChatFormatting.RED)));
            }
            case ACCESS -> {
                tooltip.add(details("access_back", emphasis("back_face", ChatFormatting.GOLD)));
                tooltip.add(details("access_link", emphasis("storage_network", ChatFormatting.AQUA)));
            }
            default -> { }
        }
        if (type.requiresExactSpeed()) {
            tooltip.add(details("working_speed", emphasis("exact_speed", ChatFormatting.GOLD, PoweredNode.FULL_SPEED_RPM),
                    emphasis("stress_capacity", ChatFormatting.GREEN)));
        } else if (type == DeviceType.CREATIVE_BEACON) {
            tooltip.add(details("working_speed", emphasis("any_speed", ChatFormatting.GOLD),
                    emphasis("stress_capacity", ChatFormatting.GREEN)));
        } else if (type.powered()) {
            tooltip.add(details("working_speed", emphasis("minimum_speed", ChatFormatting.GOLD, PoweredNode.MINIMUM_RPM),
                    emphasis("stress_capacity", ChatFormatting.GREEN)));
        }
    }

    private static void addDriveTooltip(ItemTooltipEvent event) {
        var tooltip = event.getToolTip();
        if (Screen.hasShiftDown()) {
            tooltip.add(details("drive_configure", emphasis("right_click", ChatFormatting.GOLD),
                    emphasis("sample", ChatFormatting.AQUA)));
            tooltip.add(details("drive_automation", emphasis("automation", ChatFormatting.GREEN)));
            var numbers = NumberFormat.getIntegerInstance();
            tooltip.add(details("drive_infinite",
                    emphasis("drive_items", ChatFormatting.GOLD, numbers.format(StorageDrive.ITEM_LIMIT)),
                    emphasis("drive_fluids", ChatFormatting.AQUA, numbers.format(StorageDrive.FLUID_LIMIT / 1000)),
                    emphasis("infinite", ChatFormatting.LIGHT_PURPLE)));
            tooltip.add(details("drive_reset", emphasis("reset", ChatFormatting.RED)));
        } else {
            addKeyHint(tooltip, "hold_shift", "Shift");
        }
        if (!Screen.hasControlDown()) {
            addKeyHint(tooltip, "drive_hold_ctrl", "Ctrl");
            return;
        }

        ItemStack stack = event.getItemStack();
        var data = NodeAccess.itemData(stack);
        if (!data.contains(StorageDrive.DATA, Tag.TAG_COMPOUND)) {
            data = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag();
        }
        var drive = data.getCompound(StorageDrive.DATA);
        if (!drive.contains("Item", Tag.TAG_COMPOUND) && !drive.contains("Fluid", Tag.TAG_COMPOUND)) {
            tooltip.add(details("drive_preview_unbound", emphasis("unbound", ChatFormatting.YELLOW)));
            return;
        }
        var registries = event.getContext().registries();
        if (registries == null && Minecraft.getInstance().level != null) {
            registries = Minecraft.getInstance().level.registryAccess();
        }
        if (registries == null) {
            return;
        }
        var fluid = FluidStack.parseOptional(registries, drive.getCompound("Fluid"));
        var sample = ItemStack.parseOptional(registries, drive.getCompound("Item"));
        int amount = Math.max(0, drive.getInt("Amount"));
        boolean isFluid = !fluid.isEmpty();
        if (!isFluid && sample.isEmpty()) {
            tooltip.add(details("drive_preview_unbound", emphasis("unbound", ChatFormatting.YELLOW)));
            return;
        }
        Component name = (isFluid ? fluid.getHoverName() : sample.getHoverName()).copy().withStyle(ChatFormatting.AQUA);
        String formattedAmount = NumberFormat.getIntegerInstance().format(amount);
        Component quantity = emphasis(isFluid ? "stored_millibuckets" : "stored_items", ChatFormatting.GOLD, formattedAmount);
        tooltip.add(details(amount == 0 ? "drive_preview_empty" : "drive_preview_contents", name, quantity));
        if (amount >= (isFluid ? StorageDrive.FLUID_LIMIT : StorageDrive.ITEM_LIMIT)) {
            tooltip.add(emphasis("infinite", ChatFormatting.LIGHT_PURPLE));
        }
    }

    private static Component details(String key, Object... args) {
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Number number) {
                args[i] = Component.literal(number.toString()).withStyle(ChatFormatting.GOLD);
            }
        }
        return Component.translatable("logistics.tooltip." + key, args).withStyle(ChatFormatting.GRAY);
    }

    private static Component emphasis(String key, ChatFormatting color, Object... args) {
        return Component.translatable("logistics.tooltip." + key, args).withStyle(color);
    }

    private static void addKeyHint(List<Component> tooltip, String message, String key) {
        var hotkey = Component.literal(key).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD);
        tooltip.add(Component.translatable("logistics.tooltip." + message, hotkey).withStyle(ChatFormatting.YELLOW));
    }

    @SubscribeEvent
    static void registerMapColors(RegisterColorHandlersEvent.Item event) {
        event.register((stack, layer) -> layer == 1
                ? FastColor.ARGB32.opaque(stack.getOrDefault(DataComponents.MAP_COLOR, MapItemColor.DEFAULT).rgb())
                : -1, NetworkContent.BEACON_MAP.get());
    }

    @SubscribeEvent
    static void registerScreens(RegisterMenuScreensEvent event) {
        PolymorphClient.register();
        event.register(NetworkContent.BEACON_MAP_MENU.get(), BeaconMapScreen::new);
        event.register(NetworkContent.DRIVE_MENU.get(), StorageDriveScreen::new);
        event.<NetworkMenu, AbstractContainerScreen<NetworkMenu>>register(NetworkContent.MENU.get(), (menu, inventory, title) -> switch (menu.mode) {
            case TERMINAL, CRAFTING -> new TerminalScreen(menu, inventory, title);
            case BEACON -> new BeaconScreen(menu, inventory, title);
            case TICKER -> new TickerScreen(menu, inventory, title);
            default -> new NetworkScreen(menu, inventory, title);
        });
    }

    @SubscribeEvent
    static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(NetworkContent.PASSIVE.get(), StorageBusRenderer::new);
        event.registerBlockEntityRenderer(NetworkContent.POWERED.get(), context -> new BlockEntityRenderer<PoweredNode>() {
            @Override
            public void render(PoweredNode node, float partialTick, com.mojang.blaze3d.vertex.PoseStack pose,
                    net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay) {
                boolean router = node.type().family == DeviceType.Family.ROUTER;
                boolean beacon = node.type().family == DeviceType.Family.BEACON;
                if (node.type().family == DeviceType.Family.SERVER || router || beacon) {
                    var state = node.getBlockState();
                    Direction shaftFace = ((PoweredDeviceBlock) state.getBlock()).shaftFace(state);
                    var shaft = CachedBuffers.partialFacing(AllPartialModels.SHAFT_HALF,
                            state, shaftFace);
                    pose.pushPose();
                    if (router || beacon) {
                        float scale = beacon ? 0.3125f : 0.75f;
                        if (shaftFace.getAxisDirection() == Direction.AxisDirection.POSITIVE) {
                            pose.translate((1 - scale) * shaftFace.getStepX(), (1 - scale) * shaftFace.getStepY(),
                                    (1 - scale) * shaftFace.getStepZ());
                        }
                        pose.scale(shaftFace.getAxis() == Direction.Axis.X ? scale : 1,
                                shaftFace.getAxis() == Direction.Axis.Y ? scale : 1,
                                shaftFace.getAxis() == Direction.Axis.Z ? scale : 1);
                    }
                    KineticBlockEntityRenderer.renderRotatingBuffer(node, shaft, pose,
                            buffers.getBuffer(RenderType.solid()), light);
                    pose.popPose();
                }
                if (beacon) {
                    MechanicalBeaconRenderer.render(node, partialTick, pose, buffers, light, overlay);
                }
            }

            @Override public boolean shouldRenderOffScreen(PoweredNode node) { return node.type().family == DeviceType.Family.BEACON; }
            @Override public int getViewDistance() { return 128; }
        });
    }
}
