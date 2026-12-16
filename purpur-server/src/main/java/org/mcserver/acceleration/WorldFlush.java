package org.mcserver.acceleration;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

/** One forced flush on the server thread. Only saved-data I/O futures cross world boundaries. */
public final class WorldFlush implements AutoCloseable {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.parallelWorldFlush");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackWorldFlush");
    private static volatile long[] lastSample;
    private final ArrayList<CompletableFuture<?>> writes = new ArrayList<>(3);
    private final long started = TRACK ? System.nanoTime() : 0;
    private long globalNs, dataNs, chunksNs, waitNs;
    private int worlds, overlap;

    private WorldFlush() {}

    public static WorldFlush open(boolean flush, boolean force, boolean close) {
        return (ENABLED || TRACK) && flush && force && !close ? new WorldFlush() : null;
    }

    public void globalDone() {
        if (TRACK) globalNs = System.nanoTime() - started;
    }

    public void dataDone(long start) {
        if (TRACK) dataNs += System.nanoTime() - start;
    }

    public void chunksDone(long start) {
        if (TRACK) chunksNs += System.nanoTime() - start;
    }

    public void submit(CompletableFuture<?> write) {
        if (TRACK) worlds++;
        if (ENABLED) {
            if (TRACK && !write.isDone()) {
                for (var earlier : writes) {
                    if (!earlier.isDone()) {
                        overlap++;
                        break;
                    }
                }
            }
            writes.add(write);
        } else {
            await(write);
        }
    }

    private void await(CompletableFuture<?> future) {
        long start = TRACK ? System.nanoTime() : 0;
        future.join();
        if (TRACK) waitNs += System.nanoTime() - start;
    }

    @Override
    public void close() {
        // allOf also waits for the remaining worlds when one write completes exceptionally.
        if (!writes.isEmpty()) await(CompletableFuture.allOf(writes.toArray(CompletableFuture<?>[]::new)));
        if (TRACK) {
            lastSample = new long[] {ENABLED ? 1 : 0, worlds, overlap, System.nanoTime() - started,
                globalNs, dataNs - (ENABLED ? 0 : waitNs), chunksNs, waitNs};
        }
    }

    /** MCProbe reads this on the server thread immediately after its command. */
    public static long[] lastSample() {
        long[] sample = lastSample;
        return sample == null ? null : sample.clone();
    }
}
