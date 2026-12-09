package dev.createnetworklogistics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

final class Routes {
    static boolean within(DeviceType type, Vec3 center, Vec3 point) {
        return within(type.range, center, point);
    }

    static double attachmentRange(DeviceType child, DeviceType parent) {
        return Math.min(child.range, parent.range);
    }

    static boolean within(double width, Vec3 center, Vec3 point) {
        return within(width, width, center, point);
    }

    static boolean within(double width, double height, Vec3 center, Vec3 point) {
        return withinHorizontal(width, center, point) && Math.abs(point.y - center.y) <= height / 2;
    }

    static boolean withinHorizontal(double width, Vec3 center, Vec3 point) {
        double half = width / 2;
        return Math.abs(point.x - center.x) <= half && Math.abs(point.z - center.z) <= half;
    }

    static double attachmentHeight(DeviceType child, double parentWidth, boolean parentBeacon) {
        return parentBeacon ? child.range : Math.min(child.range, parentWidth);
    }

    static boolean beaconSignal(DeviceType source, Vec3 from, DeviceType target, Vec3 to, boolean sameDimension) {
        if (source == DeviceType.CREATIVE_BEACON || target == DeviceType.CREATIVE_BEACON) {
            return true;
        }
        if (source == DeviceType.NETHERITE_MECHANICAL_BEACON || target == DeviceType.NETHERITE_MECHANICAL_BEACON) {
            return source != DeviceType.DIMENSIONAL_BEACON && target != DeviceType.DIMENSIONAL_BEACON;
        }
        return sameDimension ? withinHorizontal(source.range, from, to)
                : source == DeviceType.DIMENSIONAL_BEACON && target == DeviceType.DIMENSIONAL_BEACON;
    }

    static boolean covers(NetworkNode router, ServerLevel level, Vec3 point) {
        return covers(NetworkWorld.get(level), router, level, point, true);
    }

    static boolean covers(NetworkWorld world, NetworkNode router, ServerLevel level, Vec3 point, boolean aircraft) {
        return router != null && allowed(world, router, aircraft) && router.type().family == DeviceType.Family.ROUTER
                && router.level() == level && router.online() && within(router.type(), world.position(router), point);
    }

    static boolean allowed(NetworkWorld world, NetworkNode node, boolean aircraft) {
        return aircraft || !world.moving(node);
    }

    static boolean tickerCanUseRouter(NetworkNode ticker, NetworkNode router) {
        NetworkWorld world = NetworkWorld.get(ticker.level());
        return covers(world, router, ticker.level(), world.position(ticker), true)
                && router.settings().accessible(ticker.settings().owner);
    }

    static List<NetworkNode> tickerRouters(NetworkWorld world, NetworkNode ticker) {
        List<NetworkNode> ground = tickerRouters(world, ticker, false);
        return ground.isEmpty() && world.hasMovingNodes() ? tickerRouters(world, ticker, true) : ground;
    }

    static List<NetworkNode> tickerRouters(NetworkWorld world, NetworkNode ticker, boolean aircraft) {
        if (!allowed(world, ticker, aircraft)) {
            return List.of();
        }
        Vec3 point = world.position(ticker);
        if (ticker.settings().router != null) {
            NetworkNode selected = world.node(ticker.settings().router);
            return covers(world, selected, ticker.level(), point, aircraft)
                    && selected.settings().accessible(ticker.settings().owner) ? List.of(selected) : List.of();
        }
        return world.nodes(DeviceType.Family.ROUTER).stream()
                .filter(router -> covers(world, router, ticker.level(), point, aircraft)
                        && router.settings().accessible(ticker.settings().owner))
                .sorted(Comparator.comparingDouble((NetworkNode router) -> world.position(router).distanceToSqr(point))
                        .thenComparing(NetworkNode::id))
                .toList();
    }

    private static boolean canAttach(DeviceType child, ServerLevel level, Vec3 point, NetworkNode parent, Vec3 center) {
        DeviceType upstream = parent.type();
        boolean beacon = upstream.visibleBeacon();
        return parent.level() == level && parent.online()
                && (beacon || upstream.family == DeviceType.Family.ROUTER)
                && within(attachmentRange(child, upstream), attachmentHeight(child, upstream.range, beacon), center, point);
    }

    static boolean canBind(NetworkWorld world, NetworkNode child, NetworkNode parent) {
        if (parent == null || parent.id().equals(child.id())
                || !canAttach(child.type(), child.level(), world.position(child), parent, world.position(parent))) {
            return false;
        }
        Set<UUID> seen = new HashSet<>();
        for (NetworkNode next = parent; next != null; next = world.node(next.settings().router)) {
            if (next.id().equals(child.id()) || !seen.add(next.id())) {
                return false;
            }
        }
        return true;
    }

    static boolean bind(NetworkWorld world, NetworkNode child, NetworkNode parent) {
        if (!canBind(world, child, parent)) {
            return false;
        }
        child.settings().router = parent.id();
        child.changed();
        return true;
    }

    static NetworkNode access(NetworkWorld world, NetworkNode endpoint) {
        return access(world, endpoint, true);
    }

    static NetworkNode access(NetworkWorld world, NetworkNode endpoint, boolean aircraft) {
        if (!allowed(world, endpoint, aircraft)) {
            return null;
        }
        NetworkNode router = world.node(endpoint.settings().router);
        return covers(world, router, endpoint.level(), world.position(endpoint), aircraft) ? router : null;
    }

    static List<NetworkNode> path(NetworkWorld world, NetworkNode start, NetworkNode end, UUID player) {
        List<NetworkNode> ground = path(world, start, end, player, false);
        return ground.isEmpty() && world.hasMovingNodes() ? path(world, start, end, player, true) : ground;
    }

    static List<NetworkNode> path(NetworkWorld world, NetworkNode start, NetworkNode end, UUID player, boolean aircraft) {
        if (!canUse(start, player) || !canUse(end, player)) {
            return List.of();
        }
        var occupancy = world.transfers.bufferOccupancy();
        return world.routing(aircraft).path(start, end, id -> occupancy.getOrDefault(id, 0));
    }

    static boolean canUse(NetworkNode router, UUID player) {
        return router != null && router.type().family == DeviceType.Family.ROUTER && router.online()
                && router.settings().accessible(player);
    }

    private static NetworkNode uplink(NetworkWorld world, NetworkNode node, boolean aircraft) {
        NetworkNode next = world.node(node.settings().router);
        return next != null && allowed(world, next, aircraft)
                && canAttach(node.type(), node.level(), world.position(node), next, world.position(next)) ? next : null;
    }

    static Set<UUID> beaconReachable(NetworkWorld world, NetworkNode source, boolean reverse) {
        var beacon = world.node(source.id());
        return beacon == null ? Set.of() : reachableBeacons(world, beacon, reverse, true);
    }

    private static Set<UUID> reachableBeacons(NetworkWorld world, NetworkNode source, boolean reverse, boolean aircraft) {
        Set<UUID> visited = new HashSet<>();
        var queue = new ArrayDeque<NetworkNode>();
        queue.add(source);
        while (!queue.isEmpty()) {
            NetworkNode current = queue.removeFirst();
            if (current.online() && allowed(world, current, aircraft) && visited.add(current.id())) {
                for (NetworkNode neighbour : reverse ? world.reverseBeaconEdges(current, aircraft) : world.beaconEdges(current, aircraft)) {
                    if (!visited.contains(neighbour.id())) {
                        queue.add(neighbour);
                    }
                }
            }
        }
        return visited;
    }

    static Topology topology(NetworkWorld world, boolean aircraft) {
        var routers = new HashMap<UUID, NetworkNode>();
        var direct = new HashMap<UUID, List<NetworkNode>>();
        var uplinks = new HashMap<UUID, NetworkNode>();
        for (var router : world.nodes(DeviceType.Family.ROUTER)) {
            if (router.online() && allowed(world, router, aircraft)) {
                routers.put(router.id(), router);
                var uplink = uplink(world, router, aircraft);
                if (uplink != null) {
                    uplinks.put(router.id(), uplink);
                }
            }
        }
        var beaconGroups = new HashMap<UUID, UUID>();
        var gateways = new HashMap<UUID, List<NetworkNode>>();
        var groupByRouter = new HashMap<UUID, UUID>();
        uplinks.forEach((id, parent) -> {
            var router = routers.get(id);
            if (routers.containsKey(parent.id())) {
                direct.computeIfAbsent(id, key -> new ArrayList<>()).add(parent);
                direct.computeIfAbsent(parent.id(), key -> new ArrayList<>()).add(router);
            } else if (parent.type().family == DeviceType.Family.BEACON) {
                UUID group = beaconGroups.get(parent.id());
                if (group == null) {
                    group = parent.id();
                    var mutual = reachableBeacons(world, parent, false, aircraft);
                    mutual.retainAll(reachableBeacons(world, parent, true, aircraft));
                    for (UUID beacon : mutual) {
                        beaconGroups.put(beacon, group);
                    }
                }
                gateways.computeIfAbsent(group, key -> new ArrayList<>()).add(router);
                groupByRouter.put(id, group);
            }
        });
        return new Topology(routers, direct, groupByRouter, gateways);
    }

    static final class Topology {
        private final Map<UUID, NetworkNode> routers;
        private final Map<UUID, List<NetworkNode>> direct;
        private final Map<UUID, UUID> groupByRouter;
        private final Map<UUID, List<NetworkNode>> gateways;
        private final Map<UUID, UUID> networks = new HashMap<>();

        Topology(Map<UUID, NetworkNode> routers, Map<UUID, List<NetworkNode>> direct, Map<UUID, UUID> groupByRouter,
                 Map<UUID, List<NetworkNode>> gateways) {
            this.routers = routers;
            this.direct = direct;
            this.groupByRouter = groupByRouter;
            this.gateways = gateways;
            var pending = new ArrayDeque<UUID>();
            var visitedGroups = new HashSet<UUID>();
            for (UUID root : routers.keySet()) {
                if (networks.putIfAbsent(root, root) != null) {
                    continue;
                }
                pending.add(root);
                while (!pending.isEmpty()) {
                    UUID router = pending.removeFirst();
                    addToNetwork(direct.getOrDefault(router, List.of()), root, pending);
                    UUID group = groupByRouter.get(router);
                    if (group != null && visitedGroups.add(group)) {
                        addToNetwork(gateways.get(group), root, pending);
                    }
                }
            }
        }

        private void addToNetwork(List<NetworkNode> adjacent, UUID root, ArrayDeque<UUID> pending) {
            for (var neighbor : adjacent) {
                if (networks.putIfAbsent(neighbor.id(), root) == null) {
                    pending.add(neighbor.id());
                }
            }
        }

        boolean connected(NetworkNode start, NetworkNode end) {
            UUID component = networks.get(start.id());
            return component != null && component.equals(networks.get(end.id()));
        }

        boolean adjacent(UUID start, UUID end) {
            UUID group = groupByRouter.get(start);
            return group != null && group.equals(groupByRouter.get(end))
                    || direct.getOrDefault(start, List.of()).stream().anyMatch(neighbor -> neighbor.id().equals(end));
        }

        private record Search(UUID id, long cost, int hops) {}
        private static final Comparator<Search> ORDER = Comparator.comparingLong(Search::cost).thenComparingInt(Search::hops)
                .thenComparing(Search::id);

        List<NetworkNode> path(NetworkNode from, NetworkNode to, ToIntFunction<UUID> occupancy) {
            if (!connected(from, to)) {
                return List.of();
            }
            var previous = new HashMap<UUID, UUID>();
            var best = new HashMap<UUID, Search>();
            var queue = new PriorityQueue<>(ORDER);
            var first = new Search(from.id(), 0, 0);
            queue.add(first);
            best.put(first.id(), first);
            while (!queue.isEmpty()) {
                var current = queue.remove();
                if (best.get(current.id()) != current) {
                    continue;
                }
                if (current.id().equals(to.id())) {
                    var result = new ArrayList<NetworkNode>();
                    for (UUID id = current.id(); id != null; id = previous.get(id)) {
                        result.add(routers.get(id));
                    }
                    return result.reversed();
                }
                relax(direct.getOrDefault(current.id(), List.of()), current, occupancy, best, previous, queue);
                UUID group = groupByRouter.get(current.id());
                if (group != null) {
                    relax(gateways.get(group), current, occupancy, best, previous, queue);
                }
            }
            return List.of();
        }

        private void relax(List<NetworkNode> neighbors, Search current, ToIntFunction<UUID> occupancy,
                           Map<UUID, Search> best, Map<UUID, UUID> previous, PriorityQueue<Search> queue) {
            for (var router : neighbors) {
                UUID next = router.id();
                // Twice the mean keeps half-slot edge costs exact.
                var candidate = new Search(next, current.cost() + occupancy.applyAsInt(current.id()) + occupancy.applyAsInt(next),
                        current.hops() + 1);
                var prior = best.get(next);
                if (prior == null || ORDER.compare(candidate, prior) < 0) {
                    best.put(next, candidate);
                    previous.put(next, current.id());
                    queue.add(candidate);
                }
            }
        }
    }

    private Routes() {}
}
