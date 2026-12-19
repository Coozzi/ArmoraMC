package org.mcserver.acceleration;

/** Per-world, server-thread-only accounting for the tick-start Moonrise queue. */
public final class PostFlushBudget {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.postFlushBudget");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackPostFlushBudget");
    public static final boolean ACTIVE = ENABLED || TRACK;
    private static final int WINDOW = 20;
    private static final long SLICE_NS = 2_000_000L;
    private int remaining;
    private long windows, ticks, executed, yields, nanos, maxNs, maxPending;

    public void afterFlush(boolean shutdown, boolean emergency, long duration) {
        if (shutdown || emergency) {
            remaining = 0;
        } else if (duration >= 50_000_000L && remaining == 0) {
            remaining = WINDOW;
            ++windows;
        }
    }

    public boolean beginTick() {
        if (remaining == 0) return false;
        --remaining;
        return true;
    }

    public boolean overBudget(long elapsed) {
        return ENABLED && elapsed >= SLICE_NS;
    }

    public void record(long pending, long ran, boolean yielded, long duration) {
        if (!TRACK) return;
        ++ticks;
        executed += ran;
        if (yielded) ++yields;
        nanos += duration;
        maxNs = Math.max(maxNs, duration);
        maxPending = Math.max(maxPending, pending);
    }

    /** Start a fresh observation without changing scheduling or truncating an active window. */
    public void resetMeasurements() {
        if (!TRACK || remaining != 0) throw new IllegalStateException("Expected idle tracked queue");
        windows = ticks = executed = yields = nanos = maxNs = maxPending = 0;
    }

    public long[] snapshot() {
        return new long[] { windows, ticks, executed, yields, nanos, maxNs, maxPending };
    }
}
