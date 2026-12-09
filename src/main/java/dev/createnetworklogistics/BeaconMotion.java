package dev.createnetworklogistics;

/** Visual state only. Never saved, synchronized, or used to decide network availability. */
final class BeaconMotion {
    private static final int OPEN_TICKS = 14;
    private static final int CLOSE_TICKS = 20;
    // Integer progress keeps both endpoints exact, even when the animation reverses.
    private static final int FULL = OPEN_TICKS * CLOSE_TICKS;
    private int previous, current;
    private float angle, delta;

    void tick(boolean active) {
        previous = current;
        current = Math.clamp(current + (active ? FULL / OPEN_TICKS : -FULL / CLOSE_TICKS), 0, FULL);
        angle = (angle + delta) % 360;
        // Slow down in the same direction while closing. Keep the final angle at rest.
        delta = 1.5f * current / FULL;
    }

    float opening(float partialTick) {
        float t = (previous + (current - previous) * partialTick) / FULL;
        return t * t * (3 - 2 * t);
    }

    float rotation(float partialTick) {
        return angle + delta * partialTick;
    }

    static float height(float opening, long tick, float partialTick) {
        double phase = (tick % 64 + partialTick) * Math.PI / 32;
        return 8 + opening * (1.5f + 0.5f * (float) Math.sin(phase));
    }
}
