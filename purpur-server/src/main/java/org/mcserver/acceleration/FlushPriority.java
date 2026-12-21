package org.mcserver.acceleration;

import java.util.concurrent.atomic.LongAdder;

/** Only a synchronous live-world flush may promote its own new chunk writes. */
public final class FlushPriority {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.prioritizeFlush");
    public static final boolean TAPER = ENABLED && Boolean.getBoolean("armoramc.taperFlushPriority");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackFlushPriority");
    private static final boolean SHORT_WINDOW = Boolean.getBoolean("armoramc.shortFlushWindow");
    private static final boolean LEAN = Boolean.getBoolean("armoramc.leanSnapshot");
    private static final LongAdder promoted = new LongAdder();
    private static final LongAdder partial = new LongAdder();
    private static final LongAdder full = new LongAdder();

    private FlushPriority() {}

    public static boolean leanSnapshot(boolean flush, boolean shutdown, boolean emergency) {
        return LEAN && flush && !shutdown && !emergency;
    }

    public static int drainThreshold(boolean flush, boolean shutdown, boolean emergency) {
        return SHORT_WINDOW && flush && !shutdown && !emergency ? 32 : 100;
    }

    public static boolean useHigh(boolean flush, boolean shutdown, boolean emergency) {
        return ENABLED && flush && !shutdown && !emergency;
    }

    /** Leave the second half of the existing traversal at NORMAL to share workers with terrain.
     * This is a bound on holder visits, not dirty writes. Never pre-scan or reorder holders.
     */
    public static int highLimit(boolean flush, boolean shutdown, boolean emergency, int holders) {
        if (!useHigh(flush, shutdown, emergency)) return 0;
        return TAPER ? holders / 2 : holders;
    }

    public static void submitted() {
        promoted.increment();
    }

    public static void drained(long start, boolean last) {
        (last ? full : partial).add(System.nanoTime() - start);
    }

    public static long[] counters() {
        return new long[] {promoted.sum(), partial.sum(), full.sum()};
    }
}
