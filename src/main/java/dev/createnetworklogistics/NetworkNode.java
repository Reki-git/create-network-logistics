package dev.createnetworklogistics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

interface NetworkNode {
    BlockEntity entity();
    DeviceType type();
    Settings settings();

    default UUID id() { return settings().id; }
    default ServerLevel level() { return (ServerLevel) entity().getLevel(); }
    default BlockPos pos() { return entity().getBlockPos(); }
    default Vec3 location() { return WorldPositions.project(level(), Vec3.atCenterOf(pos())); }
    default boolean active() { return !entity().isRemoved() && level().hasChunkAt(pos()); }
    default boolean online() { return active(); }
    default double rate() { return type().capacity; }

    default void changed() {
        entity().setChanged();
        NetworkWorld world = NetworkWorld.get(level());
        if (this instanceof PoweredNode powered) {
            world.updateRelay(powered, true);
        }
        if (type().family == DeviceType.Family.BEACON) {
            world.rememberBeaconName(this);
        }
        world.invalidateRoutes();
        level().invalidateCapabilities(pos());
    }

    final class Settings {
        UUID id = UUID.randomUUID();
        UUID owner;
        UUID router;
        UUID destination;
        String name = "";
        String address = "";
        boolean shared;
        boolean accepting = true;
        int infiniteItemLimit;
        int infiniteFluidLimit;
        final Map<UUID, String> whitelist = new LinkedHashMap<>();

        boolean editable(UUID player) { return owner == null || owner.equals(player); }
        boolean listed(UUID player) { return player != null && (player.equals(owner) || whitelist.containsKey(player)); }
        boolean accessible(UUID player) { return shared || editable(player) || listed(player); }

        void read(CompoundTag root) {
            if (!root.contains("Logistics")) {
                return;
            }
            CompoundTag tag = root.getCompound("Logistics");
            if (tag.hasUUID("Id")) {
                id = tag.getUUID("Id");
            }
            owner = uuid(tag, "Owner");
            router = uuid(tag, "Router");
            destination = uuid(tag, "Destination");
            name = tag.getString("Name");
            address = tag.getString("Address");
            shared = tag.getBoolean("Shared");
            accepting = !tag.contains("Accepting") || tag.getBoolean("Accepting");
            infiniteItemLimit = Math.clamp(tag.getInt("InfiniteItemLimit"), 0,
                    com.simibubi.create.content.logistics.BigItemStack.INF - 1);
            infiniteFluidLimit = Math.max(0, tag.getInt("InfiniteFluidLimit"));
            whitelist.clear();
            for (var entry : tag.getList("Whitelist", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                CompoundTag player = (CompoundTag) entry;
                if (player.hasUUID("Id")) {
                    whitelist.put(player.getUUID("Id"), player.getString("Name"));
                }
            }
        }

        void write(CompoundTag root) {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("Id", id);
            put(tag, "Owner", owner);
            put(tag, "Router", router);
            put(tag, "Destination", destination);
            tag.putString("Name", name);
            tag.putString("Address", address);
            tag.putBoolean("Shared", shared);
            tag.putBoolean("Accepting", accepting);
            tag.putInt("InfiniteItemLimit", infiniteItemLimit);
            tag.putInt("InfiniteFluidLimit", infiniteFluidLimit);
            var players = new net.minecraft.nbt.ListTag();
            whitelist.forEach((id, name) -> {
                CompoundTag entry = new CompoundTag();
                entry.putUUID("Id", id);
                entry.putString("Name", name);
                players.add(entry);
            });
            tag.put("Whitelist", players);
            root.put("Logistics", tag);
        }

        static UUID uuid(CompoundTag tag, String key) {
            return tag.hasUUID(key) ? tag.getUUID(key) : null;
        }

        static void put(CompoundTag tag, String key, UUID id) {
            if (id != null) {
                tag.putUUID(key, id);
            }
        }
    }
}
