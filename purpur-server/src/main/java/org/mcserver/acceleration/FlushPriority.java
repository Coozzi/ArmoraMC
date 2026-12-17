package org.mcserver.acceleration;

import java.util.concurrent.atomic.LongAdder;

/** Only a synchronous live-world flush may promote its own new chunk writes. */
public final class FlushPriority {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.prioritizeFlush");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackFlushPriority");
    private static final LongAdder promoted = new LongAdder();
    private static final LongAdder partial = new LongAdder();
    private static final LongAdder full = new LongAdder();

    private FlushPriority() {}

    public static boolean useHigh(boolean flush, boolean shutdown, boolean emergency) {
        return ENABLED && flush && !shutdown && !emergency;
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
