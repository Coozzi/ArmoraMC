package org.mcserver.monitoring;

import java.util.concurrent.atomic.LongAdder;

/** Save worker pressure and optional counters. No world, chunk or NBT references. */
public final class SaveQueue implements AutoCloseable {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.queueDeflate");
    public static final boolean FLUSH = Boolean.getBoolean("armoramc.flushDeflate");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackSaveQueue");
    private static final boolean COMPACT = Boolean.getBoolean("armoramc.compactNbt");
    public static final boolean ACTIVE = ENABLED || FLUSH || TRACK || COMPACT;
    private static final ThreadLocal<SaveQueue> CURRENT = new ThreadLocal<>();
    private static final LongAdder serializations = new LongAdder();
    private static final LongAdder snapshots = new LongAdder();
    private static final LongAdder snapshotTime = new LongAdder();
    private static final LongAdder serializeWait = new LongAdder();
    private static final LongAdder serializeTime = new LongAdder();
    private static final LongAdder encodes = new LongAdder();
    private static final LongAdder encodeWait = new LongAdder();
    private static final LongAdder busy = new LongAdder();
    private static final LongAdder streams = new LongAdder();
    private static final LongAdder fastStreams = new LongAdder();
    private static final LongAdder flushes = new LongAdder();
    private static final LongAdder drain = new LongAdder();

    private final SaveQueue previous;
    private final boolean fast;

    private SaveQueue(boolean fast) {
        previous = CURRENT.get();
        this.fast = fast;
        CURRENT.set(this);
    }

    public static boolean useFlushDeflate(boolean flush, boolean shutdown, boolean emergency) {
        return FLUSH && flush && !shutdown && !emergency;
    }

    /** Scheduled and executed are separate snapshots. Only use the difference as a hint. */
    public static SaveQueue enter(long scheduled, long executed) {
        return enter(scheduled, executed, false);
    }

    public static SaveQueue enter(long scheduled, long executed, boolean fastFlush) {
        boolean pressure = scheduled - executed >= 2;
        if (TRACK && pressure) busy.increment();
        return new SaveQueue((ENABLED && pressure) || (FLUSH && fastFlush));
    }

    @Override public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }

    static boolean bufferedByMoonrise() {
        return COMPACT && CURRENT.get() != null;
    }

    static boolean fastDeflate(boolean forced) {
        if (!ACTIVE) return forced;
        SaveQueue scope = CURRENT.get();
        if (scope == null) return forced;
        boolean useFast = forced || scope.fast;
        if (TRACK) {
            streams.increment();
            if (useFast) fastStreams.increment();
        }
        return useFast;
    }

    /** One timestamp per submitted task, published before queueing. */
    public static final class Timer {
        private volatile long queued;
        private long started;
        public void queued() {
            queued = System.nanoTime();
        }
        public void started(boolean serialization) {
            started = System.nanoTime();
            long wait = started - queued;
            (serialization ? serializeWait : encodeWait).add(wait);
            (serialization ? serializations : encodes).increment();
        }

        public void serialized() {
            serializeTime.add(System.nanoTime() - started);
        }
    }

    public static long serializationNanos() {
        return serializeTime.sum();
    }

    public static void snapshot(long start) {
        snapshotTime.add(System.nanoTime() - start);
        snapshots.increment();
    }

    public static String snapshotStatus() {
        return " snapshots=" + snapshots.sum() + " snapshotNs=" + snapshotTime.sum();
    }

    public static void drained(long start) {
        drain.add(System.nanoTime() - start);
        flushes.increment();
    }

    public static String status() {
        return (ENABLED ? "queue" : "default") + " serializations=" + serializations.sum()
            + " serializeWaitNs=" + serializeWait.sum() + " encodes=" + encodes.sum()
            + " encodeWaitNs=" + encodeWait.sum() + " busy=" + busy.sum()
            + " streams=" + streams.sum() + " fast=" + fastStreams.sum()
            + " flushes=" + flushes.sum() + " drainNs=" + drain.sum();
    }
}
