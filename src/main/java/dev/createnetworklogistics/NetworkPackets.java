package dev.createnetworklogistics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.locale.Language;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

final class NetworkPackets {
    static final int TRANSLATION_BATCH = 96, TRANSLATION_KEY_LENGTH = 256, TRANSLATION_VALUE_LENGTH = 512;

    record OpenCurioTerminal() implements CustomPacketPayload {
        static final Type<OpenCurioTerminal> TYPE = new Type<>(NetworkContent.id("open_curio_terminal"));
        static final StreamCodec<RegistryFriendlyByteBuf, OpenCurioTerminal> CODEC = StreamCodec.unit(new OpenCurioTerminal());

        @Override public Type<OpenCurioTerminal> type() { return TYPE; }
    }

    record Command(int menu, int operation, int row, int revision, String value) implements CustomPacketPayload {
        static final Type<Command> TYPE = new Type<>(NetworkContent.id("command"));
        static final StreamCodec<RegistryFriendlyByteBuf, Command> CODEC = StreamCodec.of(
                (buffer, command) -> {
                    buffer.writeVarInt(command.menu);
                    buffer.writeVarInt(command.operation);
                    buffer.writeVarInt(command.row);
                    buffer.writeVarInt(command.revision);
                    buffer.writeUtf(command.value, 128);
                }, buffer -> new Command(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(),
                        buffer.readVarInt(), buffer.readUtf(128)));

        @Override public Type<Command> type() { return TYPE; }
    }

    record View(int menu, CompoundTag data) implements CustomPacketPayload {
        static final Type<View> TYPE = new Type<>(NetworkContent.id("view"));
        static final StreamCodec<RegistryFriendlyByteBuf, View> CODEC = StreamCodec.of(
                (buffer, view) -> {
                    buffer.writeVarInt(view.menu);
                    buffer.writeNbt(view.data);
                }, buffer -> new View(buffer.readVarInt(), buffer.readNbt()));

        @Override public Type<View> type() { return TYPE; }
    }

    record DriveSelection(int menu, CompoundTag sample) implements CustomPacketPayload {
        static final Type<DriveSelection> TYPE = new Type<>(NetworkContent.id("drive_selection"));
        static final StreamCodec<RegistryFriendlyByteBuf, DriveSelection> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, DriveSelection::menu, ByteBufCodecs.COMPOUND_TAG, DriveSelection::sample,
                DriveSelection::new);

        @Override public Type<DriveSelection> type() { return TYPE; }
    }

    record DriveView(int menu, CompoundTag data) implements CustomPacketPayload {
        static final Type<DriveView> TYPE = new Type<>(NetworkContent.id("drive_view"));
        static final StreamCodec<RegistryFriendlyByteBuf, DriveView> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, DriveView::menu, ByteBufCodecs.COMPOUND_TAG, DriveView::data, DriveView::new);

        @Override public Type<DriveView> type() { return TYPE; }
    }

    record BeaconMapData(int menu, CompoundTag data) implements CustomPacketPayload {
        static final Type<BeaconMapData> TYPE = new Type<>(NetworkContent.id("beacon_map"));
        static final StreamCodec<RegistryFriendlyByteBuf, BeaconMapData> CODEC = StreamCodec.of((buffer, map) -> {
            buffer.writeVarInt(map.menu);
            buffer.writeNbt(map.data);
        }, buffer -> new BeaconMapData(buffer.readVarInt(), buffer.readNbt()));

        @Override public Type<BeaconMapData> type() { return TYPE; }
    }

    record BeaconMapViewport(int menu, int request, int dimension, double x, double z, double span) implements CustomPacketPayload {
        static final Type<BeaconMapViewport> TYPE = new Type<>(NetworkContent.id("beacon_map_viewport"));
        static final StreamCodec<RegistryFriendlyByteBuf, BeaconMapViewport> CODEC = StreamCodec.of((buffer, view) -> {
            buffer.writeVarInt(view.menu);
            buffer.writeVarInt(view.request);
            buffer.writeVarInt(view.dimension);
            buffer.writeDouble(view.x);
            buffer.writeDouble(view.z);
            buffer.writeDouble(view.span);
        }, buffer -> new BeaconMapViewport(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(),
                buffer.readDouble(), buffer.readDouble(), buffer.readDouble()));

        @Override public Type<BeaconMapViewport> type() { return TYPE; }
    }

    record RouterPreview(UUID target, ResourceLocation dimension, Vec3 center, double width, boolean online, boolean beacon)
            implements CustomPacketPayload {
        static final Type<RouterPreview> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(CreateNetworkLogistics.MOD_ID, "router_geometry_preview"));
        static final StreamCodec<RegistryFriendlyByteBuf, RouterPreview> CODEC = StreamCodec.of((buffer, preview) -> {
            buffer.writeUUID(preview.target);
            buffer.writeResourceLocation(preview.dimension);
            buffer.writeDouble(preview.center.x);
            buffer.writeDouble(preview.center.y);
            buffer.writeDouble(preview.center.z);
            buffer.writeDouble(preview.width);
            buffer.writeBoolean(preview.online);
            buffer.writeBoolean(preview.beacon);
        }, buffer -> new RouterPreview(buffer.readUUID(), buffer.readResourceLocation(),
                new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble()),
                buffer.readDouble(), buffer.readBoolean(), buffer.readBoolean()));

        @Override public Type<RouterPreview> type() { return TYPE; }
    }

    record TerminalNames(int menu, Map<String, String> translations) implements CustomPacketPayload {
        static final Type<TerminalNames> TYPE = new Type<>(NetworkContent.id("terminal_names"));
        static final StreamCodec<RegistryFriendlyByteBuf, TerminalNames> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, TerminalNames::menu,
                ByteBufCodecs.map(LinkedHashMap::new, ByteBufCodecs.stringUtf8(TRANSLATION_KEY_LENGTH),
                        ByteBufCodecs.stringUtf8(TRANSLATION_VALUE_LENGTH), TRANSLATION_BATCH),
                TerminalNames::translations, TerminalNames::new);

        @Override public Type<TerminalNames> type() { return TYPE; }
    }

    static void register(IEventBus bus) {
        bus.addListener(NetworkPackets::registerPayloads);
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("1")
                .playToServer(DriveSelection.TYPE, DriveSelection.CODEC, (selection, context) -> {
                    if (context.player().containerMenu instanceof StorageDriveMenu menu && menu.containerId == selection.menu) {
                        menu.configure(selection.sample);
                    }
                })
                .playToClient(DriveView.TYPE, DriveView.CODEC, (view, context) -> {
                    if (context.player().containerMenu instanceof StorageDriveMenu menu && menu.containerId == view.menu) {
                        menu.receive(view.data);
                    }
                });
        event.registrar("1").optional().playToClient(RouterPreview.TYPE, RouterPreview.CODEC,
                (preview, context) -> RouterPlacementPreview.receive(preview));
        event.registrar("1").optional().playToClient(BeaconMapData.TYPE, BeaconMapData.CODEC, (map, context) -> {
            if (map.data != null) {
                BeaconMapView view = BeaconMapView.read(map.data);
                if (context.player().containerMenu instanceof BeaconMapMenu menu && menu.containerId == map.menu) {
                    menu.receive(view, map.data.getInt("Request"));
                } else if (map.menu == -1) {
                    BeaconMapClient.receiveHeld(view, map.data);
                }
            }
        });
        event.registrar("1").optional().playToServer(BeaconMapViewport.TYPE, BeaconMapViewport.CODEC, (viewport, context) -> {
            if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof BeaconMapMenu menu
                    && menu.containerId == viewport.menu && menu.stillValid(player)) {
                menu.setViewport(viewport);
            }
        });
        if (ModList.get().isLoaded("curios")) {
            event.registrar("1").optional().playToServer(OpenCurioTerminal.TYPE, OpenCurioTerminal.CODEC, (request, context) -> {
                if (context.player() instanceof ServerPlayer player && player.isAlive() && !player.isSpectator()
                        && player.containerMenu == player.inventoryMenu) {
                    CurioTerminalAccess.openEquipped(player);
                }
            });
        }
        event.registrar("5")
                .playToServer(Command.TYPE, Command.CODEC, (command, context) -> {
                    if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof NetworkMenu menu
                            && menu.containerId == command.menu && menu.stillValid(player)) {
                        menu.command(command);
                    }
                })
                .playToServer(TerminalNames.TYPE, TerminalNames.CODEC, (names, context) -> {
                    if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof NetworkMenu menu
                            && menu.containerId == names.menu && menu.stillValid(player)) {
                        menu.terminalNames(names.translations());
                    }
                })
                .playToClient(View.TYPE, View.CODEC, (view, context) -> {
                    if (context.player().containerMenu instanceof NetworkMenu menu && menu.containerId == view.menu
                            && view.data != null) {
                        menu.clientView = view.data;
                        var keys = view.data.getList("NameKeys", Tag.TAG_STRING);
                        if (menu.mode.hasPlayerInventory() && !keys.isEmpty()) {
                            var translations = new LinkedHashMap<String, String>();
                            Language language = Language.getInstance();
                            for (int i = 0; i < Math.min(keys.size(), TRANSLATION_BATCH); i++) {
                                String key = keys.getString(i);
                                if (key.length() <= TRANSLATION_KEY_LENGTH) {
                                    String translated = language.getOrDefault(key, "");
                                    translations.put(key, translated.substring(0, Math.min(translated.length(), TRANSLATION_VALUE_LENGTH)));
                                }
                            }
                            context.reply(new TerminalNames(menu.containerId, translations));
                        }
                    }
                });
    }

    private NetworkPackets() {}
}
