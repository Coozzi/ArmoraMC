package org.mcserver.acceleration;

import ca.spottedleaf.concurrentutil.executor.queue.PrioritisedTaskQueue;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** Run against the same concurrentutil JAR as the server. */
public final class FlushAssistChecks {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) throws InterruptedException {
        boolean enabled = Boolean.getBoolean("armoramc.assistPartialFlush");
        for (int mask = 0; mask < 8; mask++) {
            var assist = FlushAssist.begin((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, 32);
            check((assist != null) == (enabled && mask == 1));
        }
        if (!enabled) return;
        var queue = new PrioritisedTaskQueue();
        var assist = FlushAssist.begin(true, false, false, 1);
        var seen = new AtomicIntegerArray(4);
        queue.queueTask(() -> seen.incrementAndGet(0)); // unrelated, never eligible
        for (int i = 1; i <= 3; ++i) {
            int index = i;
            assist.remember(queue.queueTask(() -> seen.incrementAndGet(index)));
        }
        check(assist.tryOne() && seen.get(2) == 1 && seen.get(3) == 0);
        check(assist.tryOne() && !assist.tryOne());
        check(seen.get(0) == 0 && seen.get(1) == 0);
        check(queue.executeTask() && queue.executeTask() && !queue.executeTask());
        for (int i = 0; i < 4; ++i) check(seen.get(i) == 1);
        var cancelled = queue.queueTask(() -> seen.incrementAndGet(0));
        assist.remember(cancelled);
        check(cancelled.cancel() && !assist.tryOne() && seen.get(0) == 1);
        check(FlushAssist.status().startsWith(FlushPriority.TRACK ? " assisted=2 " : " assisted=0 assistNs=0"));

        for (int round = 0; round < 100; round++) {
            var batch = FlushAssist.begin(true, false, false, 100);
            var counts = new AtomicIntegerArray(100);
            for (int i = 0; i < 100; i++) {
                int index = i;
                batch.remember(queue.queueTask(() -> counts.incrementAndGet(index)));
            }
            Thread worker = Thread.startVirtualThread(() -> {
                while (queue.executeTask()) {}
            });
            while (batch.tryOne()) {}
            worker.join();
            for (int i = 0; i < 100; i++) check(counts.get(i) == 1);
        }
        check(queue.getTotalTasksScheduled() == queue.getTotalTasksExecuted());
        System.out.println("PASS bounded selection, cancellation, 10000 concurrent tasks and executor accounting");
    }
}
