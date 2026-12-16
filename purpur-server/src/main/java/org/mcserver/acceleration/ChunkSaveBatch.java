package org.mcserver.acceleration;

import java.util.concurrent.atomic.LongAdder;

/** Optional per-chunk timing. Dirty state and ownership stay with LevelChunk. */
public final class ChunkSaveBatch {
    public static final boolean COALESCE = Boolean.getBoolean("armoramc.coalesceChunkSaves");
    public static final boolean TRACK = COALESCE || Boolean.getBoolean("armoramc.trackChunkSaves");
    private static final int WINDOW = 2;
    private static final LongAdder snapshots = new LongAdder();
    private static final LongAdder repeats = new LongAdder();
    private static final LongAdder recent = new LongAdder();
    private static final LongAdder delayed = new LongAdder();
    private static final LongAdder encodes = new LongAdder();
    private static final LongAdder writes = new LongAdder();

    private int firstDirty, lastSnapshot;
    private boolean known, hasSnapshot;

    public void dirty(int tick) {
        firstDirty = tick;
        known = true;
    }

    public void cleared() {
        known = false;
    }

    /** Consume the first dirty transition once. Later edits cannot extend the window. */
    public int delay(int tick) {
        if (!known) return 0;
        known = false;
        int age = tick - firstDirty;
        if (age < 0 || age >= WINDOW) return 0;
        recent.increment();
        if (!COALESCE) return 0;
        delayed.increment();
        return WINDOW - age;
    }

    public void snapshot(int tick) {
        int elapsed = tick - lastSnapshot;
        if (hasSnapshot && elapsed >= 0 && elapsed <= 5) repeats.increment();
        lastSnapshot = tick;
        hasSnapshot = true;
        snapshots.increment();
    }

    public static void encoded() {
        encodes.increment();
    }

    public static void written() {
        writes.increment();
    }

    public static String status() {
        return (COALESCE ? "batch" : "observe") + " snapshots=" + snapshots.sum() + " repeats=" + repeats.sum()
            + " recent=" + recent.sum() + " delayed=" + delayed.sum() + " encodes=" + encodes.sum()
            + " writes=" + writes.sum();
    }
}
