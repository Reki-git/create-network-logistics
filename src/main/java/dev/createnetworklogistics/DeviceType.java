package dev.createnetworklogistics;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.minecraft.world.item.Rarity;

enum DeviceType {
    POTATO_SERVER(Family.SERVER, 1, 1, 0, true, false),
    ANDESITE_SERVER(Family.SERVER, 2, 5, 0, true, false),
    COPPER_SERVER(Family.SERVER, 4, 10, 0, false, true),
    BRASS_SERVER(Family.SERVER, 4, 10, 0, true, false),
    BEACON_SERVER(Family.SERVER, 16, 50, 0, true, true),
    SERVER_STORAGE_BUS(Family.BUS),
    SERVER_ACCESS_INTERFACE(Family.ACCESS),
    ANDESITE_ROUTER(Family.ROUTER, 4, 3, 31),
    COPPER_ROUTER(Family.ROUTER, 8, 6, 63),
    BRASS_ROUTER(Family.ROUTER, 16, 12, 127),
    BEACON_ROUTER(Family.ROUTER, 32, 25, 255),
    DIMENSIONAL_ROUTER(Family.ROUTER, 64, 50, Double.POSITIVE_INFINITY),
    ANDESITE_MECHANICAL_BEACON(Family.BEACON, 2, 3, 31),
    COPPER_MECHANICAL_BEACON(Family.BEACON, 4, 6, 63),
    IRON_MECHANICAL_BEACON(Family.BEACON, 8, 9, 127),
    BRASS_MECHANICAL_BEACON(Family.BEACON, 16, 12, 255),
    GOLD_MECHANICAL_BEACON(Family.BEACON, 32, 16, 511),
    DIAMOND_MECHANICAL_BEACON(Family.BEACON, 64, 25, 1023),
    NETHERITE_MECHANICAL_BEACON(Family.BEACON, 512, 50, Double.POSITIVE_INFINITY),
    DIMENSIONAL_BEACON(Family.BEACON, 64, 25, 5),
    CREATIVE_BEACON(Family.BEACON, 1, 50, Double.POSITIVE_INFINITY),
    NETWORK_TERMINAL(Family.TERMINAL),
    CRAFTING_NETWORK_TERMINAL(Family.TERMINAL),
    NETWORK_TICKER(Family.TICKER);

    enum Family {SERVER, BUS, ACCESS, ROUTER, BEACON, TERMINAL, TICKER}

    private static final Map<String, DeviceType> BY_ID = Arrays.stream(values())
            .collect(Collectors.toUnmodifiableMap(type -> type.id, Function.identity()));

    static DeviceType byId(String id) { return BY_ID.get(id); }

    final String id = name().toLowerCase(Locale.ROOT);
    final Family family;
    final int stress;
    final int capacity;
    final double range;
    final boolean items;
    final boolean fluids;

    DeviceType(Family family) {
        this(family, 0, 0, 0);
    }

    DeviceType(Family family, int stress, int capacity, double range) {
        this(family, stress, capacity, range, false, false);
    }

    DeviceType(Family family, int stress, int capacity, double range, boolean items, boolean fluids) {
        this.family = family;
        this.stress = stress;
        this.capacity = capacity;
        this.range = range;
        this.items = items;
        this.fluids = fluids;
    }

    boolean powered() {
        return stress > 0;
    }

    boolean mergesBeaconNetworks() {
        return this == NETHERITE_MECHANICAL_BEACON || this == CREATIVE_BEACON;
    }

    boolean visibleBeacon() {
        return family == Family.BEACON && !mergesBeaconNetworks();
    }

    boolean requiresExactSpeed() {
        return this == NETHERITE_MECHANICAL_BEACON || this == DIMENSIONAL_BEACON;
    }

    boolean acceptsSpeed(float speed) {
        if (this == CREATIVE_BEACON) {
            return true;
        }
        return requiresExactSpeed() ? Math.abs(speed) == PoweredNode.FULL_SPEED_RPM : Math.abs(speed) >= PoweredNode.MINIMUM_RPM;
    }

    Rarity rarity() {
        return switch (this) {
            case NETHERITE_MECHANICAL_BEACON, DIMENSIONAL_BEACON, DIMENSIONAL_ROUTER -> Rarity.EPIC;
            case BEACON_SERVER, BEACON_ROUTER, DIAMOND_MECHANICAL_BEACON -> Rarity.RARE;
            default -> Rarity.COMMON;
        };
    }

    boolean requiresDiamondPickaxe() {
        return this == DIMENSIONAL_ROUTER || this == DIAMOND_MECHANICAL_BEACON
                || this == NETHERITE_MECHANICAL_BEACON || this == DIMENSIONAL_BEACON;
    }
}
