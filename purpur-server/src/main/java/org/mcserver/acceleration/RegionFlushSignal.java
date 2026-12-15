package org.mcserver.acceleration;

import java.util.concurrent.atomic.AtomicLong;

/** Optional completion signal for full region flushes. The task count remains authoritative. */
public final class RegionFlushSignal {
    private volatile int waiters;

    public void awaitIdle(AtomicLong pending) {
        if (pending.get() == 0L) return;
        boolean interrupted = false;
        synchronized (this) {
            // Publish the waiter before rechecking the count to avoid losing the last completion.
            ++waiters;
            try {
                while (pending.get() != 0L) {
                    try {
                        wait(5L); // Preserve periodic rechecks even if a completion signal is delayed.
                    } catch (InterruptedException ignored) {
                        interrupted = true;
                    }
                }
            } finally {
                --waiters;
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    public void signalIdle() {
        if (waiters == 0) return;
        synchronized (this) {
            notifyAll();
        }
    }
}
