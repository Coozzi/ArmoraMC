package org.mcserver.acceleration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Standalone concurrency regression tests. No Minecraft classes or world are required. */
public final class RegionFlushChecks {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        RegionFlushSignal signal = new RegionFlushSignal();
        AtomicLong pending = new AtomicLong();
        signal.awaitIdle(pending);
        pending.set(2);
        int count = 8;
        CountDownLatch started = new CountDownLatch(count);
        CountDownLatch returned = new CountDownLatch(count);
        AtomicBoolean failed = new AtomicBoolean();
        Thread[] waiters = new Thread[count];
        for (int i = 0; i < count; i++) {
            boolean interrupt = (i & 1) == 0;
            waiters[i] = Thread.ofPlatform().daemon().start(() -> {
                if (interrupt) Thread.currentThread().interrupt();
                started.countDown();
                signal.awaitIdle(pending);
                if (pending.get() != 0 || Thread.currentThread().isInterrupted() != interrupt) failed.set(true);
                returned.countDown();
            });
        }
        check(started.await(5, TimeUnit.SECONDS), "Waiters did not start");
        pending.decrementAndGet();
        signal.signalIdle(); // Delayed notification after new work arrived.
        waiters[0].interrupt();
        Thread.sleep(35);
        check(returned.getCount() == count, "Returned with work still pending");
        pending.decrementAndGet();
        signal.signalIdle();
        check(returned.await(5, TimeUnit.SECONDS), "Waiters did not finish");
        check(!failed.get(), "Early return or interrupt status lost");

        // Exercise both orderings of the final decrement and the waiter registration.
        for (int i = 0; i < 2_000; ++i) {
            pending.set(1);
            Thread waiter = Thread.ofVirtual().start(() -> {
                signal.awaitIdle(pending);
                if (pending.get() != 0) failed.set(true);
            });
            if ((i & 1) == 0) Thread.yield();
            if (pending.getAndDecrement() == 1) signal.signalIdle();
            waiter.join(5000);
            check(!waiter.isAlive() && !failed.get(), "Completion race at " + i);
        }
        System.out.println("PASS region flush signal, multiple waiters, interruption and 2000 races");
    }
}
