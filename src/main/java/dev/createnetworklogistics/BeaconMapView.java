package dev.createnetworklogistics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

record BeaconMapView(int tier, ResourceLocation dimension, boolean local, Vec3 center, double span,
                     List<String> dimensions, List<Signal> signals, int accessibleCount, List<Bounds> networkBounds, boolean unified) {
    static final int SEND = 1, RECEIVE = 2, BOTH = SEND | RECEIVE;
    private static final int SNAPSHOT_LIMIT = 512;
    private static final int OUTLINE_LIMIT = 3;
    private static final List<DeviceType> TIERS = List.of(DeviceType.ANDESITE_MECHANICAL_BEACON,
            DeviceType.COPPER_MECHANICAL_BEACON, DeviceType.IRON_MECHANICAL_BEACON, DeviceType.BRASS_MECHANICAL_BEACON,
            DeviceType.GOLD_MECHANICAL_BEACON, DeviceType.DIAMOND_MECHANICAL_BEACON);

    record Signal(String name, DeviceType type, Vec3 position, boolean online, int reachable) {
        Component label() {
            return name.isBlank() ? Component.translatable("block.create_network_logistics." + type.id) : Component.literal(name);
        }
    }

    record Viewport(Vec3 center, double span) {
        static final double MIN_SPAN = 12, MAX_SPAN = 8192, LIMIT = 30_000_000;

        static Viewport of(double x, double z, double span) {
            return new Viewport(new Vec3(Math.clamp(x, -LIMIT, LIMIT), 0, Math.clamp(z, -LIMIT, LIMIT)),
                    Math.clamp(span, MIN_SPAN, MAX_SPAN));
        }

    }

    record Query(ServerLevel source, ServerLevel target, Vec3 origin, int tier, long revision, long movingTick,
                 Viewport viewport, boolean screen) {}

    record NetworkOutline(Bounds bounds, Vec3 closest) {}

    record Bounds(double minX, double minZ, double maxX, double maxZ) {
        static Bounds include(Bounds bounds, Vec3 point, DeviceType type) {
            if (!TIERS.contains(type)) {
                return bounds;
            }
            double half = type.range / 2;
            var extra = new Bounds(point.x - half, point.z - half, point.x + half, point.z + half);
            if (bounds == null) {
                return extra;
            }
            return new Bounds(Math.min(bounds.minX, extra.minX), Math.min(bounds.minZ, extra.minZ),
                    Math.max(bounds.maxX, extra.maxX), Math.max(bounds.maxZ, extra.maxZ));
        }

        CompoundTag save() {
            var data = new CompoundTag();
            data.putDouble("MinX", minX);
            data.putDouble("MinZ", minZ);
            data.putDouble("MaxX", maxX);
            data.putDouble("MaxZ", maxZ);
            return data;
        }

        static Bounds read(CompoundTag data) {
            return new Bounds(data.getDouble("MinX"), data.getDouble("MinZ"), data.getDouble("MaxX"), data.getDouble("MaxZ"));
        }
    }

    static DeviceType type(int tier) {
        return TIERS.get(normalizedTier(tier));
    }

    static int normalizedTier(int tier) {
        return Math.clamp(tier, 0, TIERS.size() - 1);
    }

    static int nextTier(int tier) {
        return (normalizedTier(tier) + 1) % TIERS.size();
    }

    static Component tierName(int tier) {
        return Component.translatable("block.create_network_logistics." + type(tier).id);
    }

    static BeaconMapView grid(int tier, ResourceLocation dimension, Vec3 center) {
        return new BeaconMapView(tier, dimension, true, center, type(tier).range, List.of(), List.of(), 0, List.of(), false);
    }

    BeaconMapView at(Vec3 position) {
        return at(new Viewport(position, span));
    }

    BeaconMapView at(Viewport viewport) {
        return center.equals(viewport.center()) && span == viewport.span() ? this : new BeaconMapView(tier, dimension,
                local, viewport.center(), viewport.span(), dimensions, signals, accessibleCount, networkBounds, unified);
    }

    Viewport centeredOn(Vec3 position) {
        return Viewport.of(position.x, position.z, span);
    }

    static List<String> dimensions(ServerPlayer player) {
        return player.serverLevel().getServer().levelKeys().stream().map(key -> key.location().toString()).sorted().toList();
    }

    static Query query(ServerPlayer player, int tier, ServerLevel targetLevel) {
        return query(player, tier, targetLevel, null, false);
    }

    static Query query(ServerPlayer player, int tier, ServerLevel targetLevel, Viewport viewport, boolean screen) {
        ServerLevel level = player.serverLevel();
        NetworkWorld world = NetworkWorld.get(level);
        return new Query(level, targetLevel, WorldPositions.project(level, player.position()), tier, world.revision(),
                world.hasMovingBeacons() ? level.getGameTime() : 0, viewport, screen);
    }

    static BeaconMapView build(ServerPlayer player, Query query, List<String> dimensions) {
        ServerLevel playerLevel = query.source();
        ServerLevel targetLevel = query.target();
        Vec3 playerPos = query.origin();
        int tier = query.tier();
        boolean local = playerLevel == targetLevel;
        DeviceType selected = type(tier);
        NetworkWorld world = NetworkWorld.get(playerLevel);
        boolean unified = world.unifiesBeaconNetworks();
        var beacons = world.nodes(DeviceType.Family.BEACON).stream()
                .filter(beacon -> beacon.type().visibleBeacon() && beacon.settings().accessible(player.getUUID())).toList();
        var direct = new HashMap<NetworkNode, Integer>();
        for (NetworkNode beacon : beacons) {
            if (beacon.online()) {
                Vec3 position = world.position(beacon);
                int directions = direct(selected, playerPos, beacon.type(), position, playerLevel == beacon.level());
                if (directions != 0) {
                    direct.put(beacon, directions);
                }
            }
        }
        var reachable = new HashMap<>(direct);
        trace(world, player, direct, reachable, SEND);
        trace(world, player, direct, reachable, RECEIVE);
        Vec3 center = query.viewport() != null ? query.viewport().center() : local ? playerPos : beacons.stream().filter(beacon -> beacon.level() == targetLevel)
                .min(Comparator.<NetworkNode, Boolean>comparing(beacon -> !reachable.containsKey(beacon))
                        .thenComparingDouble(beacon -> world.position(beacon).distanceToSqr(playerPos))
                        .thenComparing(NetworkNode::id))
                .map(world::position).orElseGet(() -> Vec3.atCenterOf(targetLevel.getSharedSpawnPos()));
        double span = query.viewport() == null ? selected.range : query.viewport().span();
        var markers = new ArrayList<Signal>();
        var onlineBeacons = new HashSet<NetworkNode>();
        Vec3 nearestBeacon = null;
        var centerProximity = outlineProximity(center, span);
        for (NetworkNode beacon : beacons) {
            int access = reachable.getOrDefault(beacon, 0);
            if (query.screen() && access == 0) {
                continue;
            }
            if (!unified && query.screen() && beacon.online()) {
                onlineBeacons.add(beacon);
            }
            if (beacon.level() == targetLevel) {
                Vec3 position = world.position(beacon);
                markers.add(new Signal(beacon.settings().name, beacon.type(), position, beacon.online(), access));
                if (query.screen() && Routes.withinHorizontal(span, center, position)
                        && (nearestBeacon == null || centerProximity.compare(position, nearestBeacon) < 0)) {
                    nearestBeacon = position;
                }
            }
        }
        int accessibleCount = (int) markers.stream().filter(marker -> marker.reachable() != 0).count();
        markers.sort(Comparator.<Signal, Boolean>comparing(marker -> marker.reachable() == 0)
                .thenComparing(marker -> !Routes.withinHorizontal(span, center, marker.position()))
                .thenComparingDouble(marker -> marker.position().distanceToSqr(center))
                .thenComparing(Signal::name).thenComparing(marker -> marker.type().id));
        var criterion = outlineProximity(nearestBeacon == null ? center : nearestBeacon, center, span);
        return new BeaconMapView(tier, targetLevel.dimension().location(), local, center, span, dimensions,
                List.copyOf(markers.subList(0, Math.min(markers.size(), SNAPSHOT_LIMIT))), accessibleCount,
                unified ? List.of() : networkBounds(world, targetLevel, query.screen() ? onlineBeacons : reachable.keySet(), criterion), unified);
    }

    private static List<Bounds> networkBounds(NetworkWorld world, ServerLevel level, java.util.Set<NetworkNode> candidates,
                                              Comparator<Vec3> proximity) {
        var unvisited = new HashSet<>(candidates);
        var pending = new ArrayDeque<NetworkNode>();
        var outlines = new ArrayList<NetworkOutline>();
        for (NetworkNode root : candidates) {
            if (!unvisited.remove(root)) {
                continue;
            }
            Bounds bounds = null;
            Vec3 closest = null;
            pending.add(root);
            while (!pending.isEmpty()) {
                NetworkNode beacon = pending.removeFirst();
                Vec3 position = world.position(beacon);
                if (beacon.level() == level && TIERS.contains(beacon.type())) {
                    bounds = Bounds.include(bounds, position, beacon.type());
                    if (closest == null || proximity.compare(position, closest) < 0) {
                        closest = position;
                    }
                }
                for (NetworkNode neighbor : world.beaconEdges(beacon, true)) {
                    if (unvisited.contains(neighbor) && world.signalLink(neighbor, beacon)) {
                        unvisited.remove(neighbor);
                        pending.add(neighbor);
                    }
                }
            }
            if (bounds != null) {
                outlines.add(new NetworkOutline(bounds, closest));
            }
        }
        return nearestOutlines(outlines, proximity);
    }

    static Comparator<Vec3> outlineProximity(Vec3 center, double span) {
        return outlineProximity(center, center, span);
    }

    static Comparator<Vec3> outlineProximity(Vec3 origin, Vec3 center, double span) {
        var upperLeft = center.add(-span / 2, 0, -span / 2);
        return Comparator.comparingDouble((Vec3 point) -> horizontalDistanceSquared(point, origin))
                .thenComparingDouble(point -> horizontalDistanceSquared(point, upperLeft))
                .thenComparingDouble(Vec3::z).thenComparingDouble(Vec3::x);
    }

    static List<Bounds> nearestOutlines(List<NetworkOutline> outlines, Comparator<Vec3> proximity) {
        var byBounds = Comparator.comparingDouble(Bounds::minZ).thenComparingDouble(Bounds::minX)
                .thenComparingDouble(Bounds::maxZ).thenComparingDouble(Bounds::maxX);
        return outlines.stream().sorted(Comparator.comparing(NetworkOutline::closest, proximity)
                        .thenComparing(NetworkOutline::bounds, byBounds))
                .limit(OUTLINE_LIMIT).map(NetworkOutline::bounds).toList();
    }

    private static double horizontalDistanceSquared(Vec3 point, Vec3 origin) {
        double x = point.x - origin.x;
        double z = point.z - origin.z;
        return x * x + z * z;
    }

    private static void trace(NetworkWorld world, ServerPlayer player, Map<NetworkNode, Integer> direct,
                              Map<NetworkNode, Integer> reachable, int direction) {
        var pending = new ArrayDeque<NetworkNode>();
        direct.forEach((beacon, flags) -> {
            if ((flags & direction) != 0) {
                pending.add(beacon);
            }
        });
        while (!pending.isEmpty()) {
            NetworkNode current = pending.removeFirst();
            for (NetworkNode neighbor : direction == SEND ? world.beaconEdges(current, true) : world.reverseBeaconEdges(current, true)) {
                int flags = reachable.getOrDefault(neighbor, 0);
                if ((flags & direction) == 0 && neighbor.online()
                        && (neighbor.type().mergesBeaconNetworks() || neighbor.settings().accessible(player.getUUID()))) {
                    reachable.put(neighbor, flags | direction);
                    pending.add(neighbor);
                }
            }
        }
    }

    static int direct(DeviceType here, Vec3 center, DeviceType there, Vec3 beacon, boolean sameDimension) {
        int send = Routes.beaconSignal(here, center, there, beacon, sameDimension) ? SEND : 0;
        int receive = Routes.beaconSignal(there, beacon, here, center, sameDimension) ? RECEIVE : 0;
        return send | receive;
    }

    boolean onMap(Vec3 point) {
        return Routes.withinHorizontal(span, center, point);
    }

    CompoundTag save() {
        var data = new CompoundTag();
        data.putInt("Tier", tier);
        data.putString("Dimension", dimension.toString());
        data.putBoolean("Local", local);
        data.put("Center", writePoint(center));
        data.putDouble("Span", span);
        data.putInt("Accessible", accessibleCount);
        data.putBoolean("Unified", unified);
        var outlines = new ListTag();
        networkBounds.forEach(bounds -> outlines.add(bounds.save()));
        data.put("Networks", outlines);
        var levels = new ListTag();
        dimensions.forEach(level -> levels.add(StringTag.valueOf(level)));
        data.put("Dimensions", levels);
        var markers = new ListTag();
        for (Signal signal : signals) {
            var marker = writePoint(signal.position());
            marker.putString("Name", signal.name());
            marker.putString("Type", signal.type().id);
            marker.putBoolean("Online", signal.online());
            marker.putByte("Reachable", (byte) signal.reachable());
            markers.add(marker);
        }
        data.put("Signals", markers);
        return data;
    }

    static BeaconMapView read(CompoundTag data) {
        var levels = new ArrayList<String>();
        for (Tag tag : data.getList("Dimensions", Tag.TAG_STRING)) {
            levels.add(tag.getAsString());
        }
        var signals = new ArrayList<Signal>();
        for (Tag tag : data.getList("Signals", Tag.TAG_COMPOUND)) {
            CompoundTag marker = (CompoundTag) tag;
            DeviceType type = DeviceType.byId(marker.getString("Type"));
            if (type == null && marker.contains("Type", Tag.TAG_INT)) {
                int oldTier = marker.getInt("Type") - 12; // Older menus put the retired router before the beacon grades.
                type = oldTier == 7 ? DeviceType.DIMENSIONAL_BEACON : oldTier >= 0 && oldTier < TIERS.size() ? TIERS.get(oldTier) : null;
            }
            if (type != null && type.visibleBeacon()) {
                signals.add(new Signal(marker.getString("Name"), type, readPoint(marker), marker.getBoolean("Online"),
                        marker.getByte("Reachable") & BOTH));
            }
        }
        var outlines = new ArrayList<Bounds>();
        for (Tag tag : data.getList("Networks", Tag.TAG_COMPOUND)) {
            outlines.add(Bounds.read((CompoundTag) tag));
        }
        if (!data.contains("Networks", Tag.TAG_LIST) && data.contains("NetworkBounds", Tag.TAG_COMPOUND)) {
            outlines.add(Bounds.read(data.getCompound("NetworkBounds")));
        }
        int tier = normalizedTier(data.getInt("Tier"));
        double span = data.getDouble("Span");
        if (tier != data.getInt("Tier") || !Double.isFinite(span) || span < Viewport.MIN_SPAN || span > Viewport.MAX_SPAN) {
            span = type(tier).range;
        }
        return new BeaconMapView(tier, ResourceLocation.parse(data.getString("Dimension")), data.getBoolean("Local"),
                readPoint(data.getCompound("Center")), span, List.copyOf(levels), List.copyOf(signals),
                data.getInt("Accessible"), List.copyOf(outlines), data.getBoolean("Unified"));
    }

    private static CompoundTag writePoint(Vec3 position) {
        var tag = new CompoundTag();
        tag.putDouble("X", position.x);
        tag.putDouble("Y", position.y);
        tag.putDouble("Z", position.z);
        return tag;
    }

    private static Vec3 readPoint(CompoundTag tag) {
        return new Vec3(tag.getDouble("X"), tag.getDouble("Y"), tag.getDouble("Z"));
    }
}
