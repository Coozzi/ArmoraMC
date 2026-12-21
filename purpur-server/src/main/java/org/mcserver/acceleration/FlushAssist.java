package org.mcserver.acceleration;

import ca.spottedleaf.concurrentutil.executor.PrioritisedExecutor.PrioritisedTask;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.LongAdder;

/** Main-thread handles to already scheduled serialization tasks from one live flush. */
public final class FlushAssist {
    private static final boolean ENABLED = Boolean.getBoolean("armoramc.assistPartialFlush");
    private static final LongAdder executed = new LongAdder();
    private static final LongAdder elapsed = new LongAdder();
    private final int limit;
    private final ArrayDeque<PrioritisedTask> pending;

    private FlushAssist(int limit) {
        this.limit = limit;
        pending = new ArrayDeque<>(limit);
    }

    public static FlushAssist begin(boolean flush, boolean shutdown, boolean emergency, int threshold) {
        return ENABLED && flush && !shutdown && !emergency ? new FlushAssist(threshold + 1) : null;
    }

    public void remember(PrioritisedTask task) {
        // Dropping a handle leaves the actual task in its original executor.
        if (pending.size() == limit) pending.removeFirst();
        pending.addLast(task);
    }

    /** Called only above the existing drain threshold. Recheck the backlog after each success. */
    public boolean tryOne() {
        for (PrioritisedTask task; (task = pending.pollFirst()) != null;) {
            long start = FlushPriority.TRACK ? System.nanoTime() : 0L;
            // execute atomically claims a queued task. A worker may have already taken it.
            if (!task.execute()) continue;
            if (FlushPriority.TRACK) {
                elapsed.add(System.nanoTime() - start);
                executed.increment();
            }
            return true;
        }
        return false;
    }

    public static String status() {
        return " assisted=" + executed.sum() + " assistNs=" + elapsed.sum();
    }
}
