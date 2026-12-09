package dev.createnetworklogistics;

final class BeaconMapWarmup {
    static final int TICKS = 20;
    private Object selection;
    private Object world;
    private int since;
    private int last;
    private int nextQuery;

    void observe(Object current, Object dimension, int tick) {
        if (current != selection || dimension != world || tick < last || tick - last > 1) {
            selection = current;
            world = dimension;
            since = tick;
            nextQuery = tick + TICKS;
        }
        last = tick;
    }

    boolean ready(Object current, Object dimension, int tick) {
        return current != null && current == selection && world == dimension && tick >= since + TICKS && tick - last <= 1;
    }

    boolean startQuery(Object current, Object dimension, int tick) {
        if (!ready(current, dimension, tick) || tick < nextQuery) {
            return false;
        }
        nextQuery = tick + TICKS;
        return true;
    }
}
