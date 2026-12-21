package org.mcserver.acceleration;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** One forced flush on the server thread. Only saved-data I/O futures cross world boundaries. */
public final class WorldFlush implements AutoCloseable {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.parallelWorldFlush");
    /** Submit every world's saved data before the first chunk pass. Implies deferred waits. */
    public static final boolean EARLY = Boolean.getBoolean("armoramc.earlyWorldData");
    /** Submit chunk saves for every world before the player pass, then drain and sync chunk I/O after it. */
    public static final boolean CHUNKS_FIRST = Boolean.getBoolean("armoramc.chunksBeforePlayers");
    /** Saved-data futures are awaited together when the batch closes instead of after each world. */
    public static final boolean DEFER = ENABLED || EARLY || CHUNKS_FIRST;
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackWorldFlush");
    /** Reuse the level directory's FileStore for the low disk space check. Usable space is still read each call. */
    public static final boolean CACHE_STORE = Boolean.getBoolean("armoramc.cacheDiskStore");
    private static final ThreadLocal<WorldFlush> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<WorldFlush> DEFERRING = new ThreadLocal<>();
    private static final ConcurrentHashMap<String, LongAdder> WRITTEN = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, LongAdder> ENCODED = new ConcurrentHashMap<>();
    private static volatile long[] lastSample;
    private static volatile long[] lastOuter;
    private final ArrayList<CompletableFuture<?>> writes = new ArrayList<>(3);
    private final ArrayList<Runnable> drains = new ArrayList<>(3);
    private final long started = TRACK ? System.nanoTime() : 0;
    private final WorldFlush previous = TRACK ? CURRENT.get() : null;
    private boolean global = true;
    private long globalNs, dataNs, chunksNs, waitNs, eventNs, loopNs, drainNs, syncNs, savedHolderNs, encodeNs;
    private long dataCpuNs, loopCpuNs;
    private int worlds, overlap, holders, savedChunks, savedEntities, savedPoi, globalFiles, worldFiles;

    private WorldFlush() {
        if (TRACK) CURRENT.set(this);
    }

    public static WorldFlush open(boolean flush, boolean force, boolean close) {
        return (DEFER || TRACK) && flush && force && !close ? new WorldFlush() : null;
    }

    /** True when the caller must run every world's event and saved-data submission before any chunk pass. */
    public boolean early() {
        return EARLY;
    }

    /** The tracked flush on this thread, or null. Only server-thread phases inside saveAllChunks see one. */
    public static WorldFlush current() {
        return TRACK ? CURRENT.get() : null;
    }

    public void globalDone() {
        global = false;
        if (TRACK) globalNs = System.nanoTime() - started;
    }

    /** Classify saved-data snapshots taken from now on as global or per-world. */
    public void globalPhase(boolean value) {
        global = value;
    }

    /** Chunks-first order: global data is saved after the world passes, so time only that call. */
    public void globalDone(long start) {
        global = false;
        if (TRACK) globalNs = System.nanoTime() - start;
    }

    /** While open, a forced chunk save on this thread hands its final drain and region sync to this batch. */
    public void beginDeferredDrains() {
        DEFERRING.set(this);
    }

    public void endDeferredDrains() {
        DEFERRING.remove();
    }

    public static WorldFlush deferringDrain() {
        return CHUNKS_FIRST ? DEFERRING.get() : null;
    }

    public void deferDrain(Runnable drain) {
        drains.add(drain);
    }

    /** Run every deferred chunk drain in world order. Each runs even if an earlier one fails. */
    public void runDrains() {
        if (drains.isEmpty()) return;
        long start = TRACK ? System.nanoTime() : 0;
        RuntimeException failure = null;
        try {
            for (Runnable drain : drains) {
                try {
                    drain.run();
                } catch (RuntimeException error) {
                    if (failure == null) failure = error;
                    else failure.addSuppressed(error);
                }
            }
        } finally {
            drains.clear();
            if (TRACK) chunksNs += System.nanoTime() - start;
        }
        if (failure != null) throw failure;
    }

    public void eventDone(long start) {
        if (TRACK) eventNs += System.nanoTime() - start;
    }

    /** cpuStart comes from {@link #threadCpu()} on the same thread. */
    public void dataDone(long start, long cpuStart) {
        if (TRACK) {
            dataNs += System.nanoTime() - start;
            dataCpuNs += threadCpu() - cpuStart;
        }
    }

    /** CPU time of the calling thread while tracking, otherwise 0. */
    public static long threadCpu() {
        return TRACK ? Cpu.THREADS.getCurrentThreadCpuTime() : 0L;
    }

    private static final class Cpu {
        static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
    }

    public void chunksDone(long start) {
        if (TRACK) chunksNs += System.nanoTime() - start;
    }

    public void loopDone(long start, long cpuStart, int visited, int chunks, int entities, int poi) {
        loopNs += System.nanoTime() - start;
        loopCpuNs += threadCpu() - cpuStart;
        holders += visited;
        savedChunks += chunks;
        savedEntities += entities;
        savedPoi += poi;
    }

    /** Time inside holder saves that wrote a chunk, entity or POI snapshot. */
    public void holderSaved(long start) {
        savedHolderNs += System.nanoTime() - start;
    }

    /** Saved-data codec encoding on the server thread, by type id. */
    public void dataEncoded(String id, long start) {
        long elapsed = System.nanoTime() - start;
        encodeNs += elapsed;
        ENCODED.computeIfAbsent((global ? "global " : "world ") + id, key -> new LongAdder()).add(elapsed);
    }

    public void drainDone(long start) {
        drainNs += System.nanoTime() - start;
    }

    public void syncDone(long start) {
        syncNs += System.nanoTime() - start;
    }

    /** Dirty saved-data snapshots taken inside this flush, by type id. */
    public void dataWritten(Iterable<String> ids) {
        for (String id : ids) {
            if (global) globalFiles++;
            else worldFiles++;
            WRITTEN.computeIfAbsent((global ? "global " : "world ") + id, key -> new LongAdder()).increment();
        }
    }

    public void submit(CompletableFuture<?> write) {
        if (TRACK) worlds++;
        if (DEFER) {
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
        try {
            if (DEFERRING.get() == this) DEFERRING.remove();
            try {
                // Region syncs submitted before an exception still run before the command returns.
                runDrains();
            } finally {
                // allOf also waits for the remaining worlds when one write completes exceptionally.
                if (!writes.isEmpty()) await(CompletableFuture.allOf(writes.toArray(CompletableFuture<?>[]::new)));
            }
            if (TRACK) {
                lastSample = new long[] {CHUNKS_FIRST ? 3 : EARLY ? 2 : ENABLED ? 1 : 0, worlds, overlap, System.nanoTime() - started,
                    globalNs, dataNs - (DEFER ? 0 : waitNs), chunksNs, waitNs,
                    eventNs, loopNs, drainNs, syncNs, holders, savedChunks, savedEntities, savedPoi,
                    globalFiles, worldFiles, savedHolderNs, encodeNs, dataCpuNs, loopCpuNs};
            }
        } finally {
            if (TRACK) {
                if (previous == null) CURRENT.remove();
                else CURRENT.set(previous);
            }
        }
    }

    /** Whole saveEverything call and its trailing low disk space check, recorded by the server thread. */
    public static void outer(long total, long disk) {
        if (TRACK) lastOuter = new long[] {total, disk};
    }

    /** MCProbe reads this on the server thread immediately after its command. */
    public static long[] lastSample() {
        long[] sample = lastSample;
        return sample == null ? null : sample.clone();
    }

    public static long[] lastOuter() {
        long[] sample = lastOuter;
        return sample == null ? null : sample.clone();
    }

    /** Total encoding nanoseconds by type since startup. */
    public static Map<String, Long> encoded() {
        var copy = new TreeMap<String, Long>();
        ENCODED.forEach((id, total) -> copy.put(id, total.sum()));
        return copy;
    }

    public static Map<String, Long> written() {
        var copy = new TreeMap<String, Long>();
        WRITTEN.forEach((id, count) -> copy.put(id, count.sum()));
        return copy;
    }
}
