package dev.createnetworklogistics;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkDataEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@Mod(CreateNetworkLogistics.MOD_ID)
public final class CreateNetworkLogistics {
    public static final String MOD_ID = "create_network_logistics";

    public CreateNetworkLogistics(IEventBus modBus) {
        NetworkContent.register(modBus);
        NetworkPackets.register(modBus);
        NeoForge.EVENT_BUS.addListener(CreateNetworkLogistics::serverTick);
        NeoForge.EVENT_BUS.addListener(NodeAccess::prioritizeDevicePlacement);
        NeoForge.EVENT_BUS.addListener(BeaconMapItem::tickHeld);
        NeoForge.EVENT_BUS.addListener(CreateNetworkLogistics::saveNetworkNodes);
        NeoForge.EVENT_BUS.addListener(CreateNetworkLogistics::saveNetworkTable);
    }

    private static void serverTick(ServerTickEvent.Post event) {
        var level = event.getServer().overworld();
        NetworkWorld.get(level).tick(level);
    }

    private static void saveNetworkNodes(ChunkDataEvent.Save event) {
        if (event.getLevel() instanceof ServerLevel level && level.getServer().overworld() != null
                && level.getServer().isSameThread() && event.getChunk() instanceof LevelChunk chunk) {
            for (var entity : chunk.getBlockEntities().values()) {
                if (entity instanceof PoweredNode node && node.type().family == DeviceType.Family.SERVER && !node.isVirtual()) {
                    NetworkWorld.get(level).rememberServer(node);
                }
            }
        }
    }

    private static void saveNetworkTable(LevelEvent.Save event) {
        if (event.getLevel() instanceof ServerLevel level && level.getServer().overworld() != null
                && level.getServer().isSameThread() && NetworkWorld.get(level).isDirty()) {
            // Chunk saves can update a snapshot after vanilla has saved the overworld's data storage.
            level.getServer().overworld().getDataStorage().save();
        }
    }
}
