package dev.createnetworklogistics;

import java.util.HashMap;
import java.util.UUID;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

final class NetworkAdvancements {
    private static final String CRITERION = "network_event";
    private static final ResourceLocation BEACON_LINK = NetworkContent.id("high_speed_communication");
    private static final ResourceLocation HANDSHAKE = NetworkContent.id("handshake");
    private static final ResourceLocation PORTABLE_ACCESS = NetworkContent.id("portable_access");

    static void visitServer(ServerPlayer player, boolean portable) {
        award(player, player.serverLevel().getServer().getAdvancements().get(HANDSHAKE));
        if (portable) {
            award(player, player.serverLevel().getServer().getAdvancements().get(PORTABLE_ACCESS));
        }
    }

    static void checkBeaconLinks(NetworkWorld world, ServerLevel level) {
        var server = level.getServer();
        var advancement = server.getAdvancements().get(BEACON_LINK);
        if (advancement == null) {
            return;
        }
        var eligible = new HashMap<UUID, ServerPlayer>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.getAdvancements().getOrStartProgress(advancement).isDone()) {
                eligible.put(player.getUUID(), player);
            }
        }
        if (eligible.isEmpty()) {
            return;
        }
        for (NetworkNode beacon : world.nodes(DeviceType.Family.BEACON)) {
            var owner = eligible.get(beacon.settings().owner);
            if (owner == null || world.beaconEdges(beacon, true).isEmpty()) {
                continue;
            }
            var inbound = Routes.beaconReachable(world, beacon, true);
            if (inbound.size() > 1 && Routes.beaconReachable(world, beacon, false).stream()
                    .anyMatch(id -> !id.equals(beacon.id()) && inbound.contains(id))) {
                award(owner, advancement);
                eligible.remove(owner.getUUID());
                if (eligible.isEmpty()) {
                    return;
                }
            }
        }
    }

    private static void award(ServerPlayer player, AdvancementHolder advancement) {
        if (advancement != null) {
            player.getAdvancements().award(advancement, CRITERION);
        }
    }

    private NetworkAdvancements() {}
}
