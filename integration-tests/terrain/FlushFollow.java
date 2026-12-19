package org.mcserver.test;

import ca.spottedleaf.concurrentutil.executor.PrioritisedExecutor;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import java.util.Arrays;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.mcserver.acceleration.CleanLoadedChunks;
import org.mcserver.acceleration.FlushPriority;
import org.mcserver.monitoring.SaveQueue;

/** Inspect the same Overworld queues before and after the blocking command. */
final class FlushFollow {
    private final PrioritisedExecutor[] queues;
    private final long[] ticks = new long[240];
    private final long[] counters;
    private final long[] cleanCounters;
    private final String before;
    private long[] atReturn;
    private String after;
    private int count;
    private long reportNs;

    FlushFollow(World world) {
        this(world, null);
    }

    FlushFollow(World world, long[] cleanBefore) {
        var scheduler = ((ChunkSystemServerLevel) ((CraftWorld) world).getHandle()).moonrise$getChunkTaskScheduler();
        queues = new PrioritisedExecutor[] {scheduler.parallelGenExecutor, scheduler.loadExecutor,
                scheduler.saveExecutor, scheduler.compressionExecutor, scheduler.ioExecutor};
        before = SaveQueue.status();
        counters = FlushPriority.counters();
        cleanCounters = CleanLoadedChunks.TRACK
                ? (cleanBefore != null ? cleanBefore : CleanLoadedChunks.counters())
                : null;
    }

    private long[] snapshot() {
        long[] values = new long[queues.length * 2];
        for (int i = 0; i < queues.length; ++i) {
            values[2 * i] = queues[i].getTotalTasksScheduled();
            values[2 * i + 1] = queues[i].getTotalTasksExecuted();
        }
        return values;
    }

    void returned() {
        atReturn = snapshot();
        long[] end = FlushPriority.counters();
        for (int i = 0; i < end.length; ++i) counters[i] = end[i] - counters[i];
        after = SaveQueue.status();
    }

    void record(long duration) {
        ticks[count++] = duration;
    }

    boolean complete() {
        return count == ticks.length;
    }

    void reported(long start) {
        reportNs = System.nanoTime() - start;
    }

    String report(long elapsed, long cpu, long heap) {
        String base = "TERRAIN_FOLLOW " + FlushPriority.ENABLED + " " + elapsed + " "
                + cpu + " " + heap + " " + Arrays.toString(counters) + "|" + before + "|" + after
                + "|" + Arrays.toString(atReturn) + "|" + Arrays.toString(snapshot()) + "|" + Arrays.toString(ticks)
                + "|" + FlushPriority.TAPER + "|" + reportNs;
        if (cleanCounters == null) return base;
        long[] end = CleanLoadedChunks.counters();
        long[] delta = new long[end.length];
        for (int i = 0; i < end.length; ++i) delta[i] = end[i] - cleanCounters[i];
        return base + "|" + CleanLoadedChunks.ENABLED + "|" + Arrays.toString(delta);
    }
}
