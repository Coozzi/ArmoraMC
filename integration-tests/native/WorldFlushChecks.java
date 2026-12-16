package org.mcserver.acceleration;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class WorldFlushChecks {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        check(WorldFlush.open(false, true, false) == null);
        check(WorldFlush.open(true, false, false) == null);
        check(WorldFlush.open(true, true, true) == null);
        if (!WorldFlush.ENABLED && !WorldFlush.TRACK) {
            check(WorldFlush.open(true, true, false) == null);
            return;
        }
        try (var batch = WorldFlush.open(true, true, false)) {
            batch.globalDone();
            long start = System.nanoTime();
            batch.submit(CompletableFuture.completedFuture(null));
            batch.dataDone(start);
        }
        if (WorldFlush.TRACK) {
            long[] first = WorldFlush.lastSample();
            check(first[1] == 1 && first[0] == (WorldFlush.ENABLED ? 1 : 0));
            first[1] = 99;
            check(WorldFlush.lastSample()[1] == 1);
        }
        if (!WorldFlush.ENABLED) {
            try (var batch = WorldFlush.open(true, true, false)) {
                batch.submit(CompletableFuture.failedFuture(new IllegalStateException()));
                throw new AssertionError("serial write failure was swallowed");
            } catch (CompletionException expected) {
                check(expected.getCause() instanceof IllegalStateException);
            }
            return;
        }
        for (boolean fail : new boolean[] {false, true}) {
            var first = new CompletableFuture<Void>();
            var last = new CompletableFuture<Void>();
            var submitted = new CountDownLatch(1);
            var done = CompletableFuture.runAsync(() -> {
                try (var batch = WorldFlush.open(true, true, false)) {
                    batch.submit(first);
                    batch.submit(last);
                    submitted.countDown();
                }
            });
            check(submitted.await(5, TimeUnit.SECONDS));
            if (fail) first.completeExceptionally(new IllegalStateException());
            else first.complete(null);
            try {
                done.get(100, TimeUnit.MILLISECONDS);
                throw new AssertionError("flush returned before the final write");
            } catch (TimeoutException expected) {
                last.complete(null);
            }
            try {
                done.orTimeout(5, TimeUnit.SECONDS).join();
                check(!fail);
            } catch (CompletionException expected) {
                check(fail && expected.getCause() instanceof IllegalStateException);
            }
        }
        // A world event failure must remain primary while the scope drains submitted work.
        try (var batch = WorldFlush.open(true, true, false)) {
            batch.submit(CompletableFuture.failedFuture(new IllegalStateException()));
            throw new IllegalArgumentException();
        } catch (IllegalArgumentException expected) {
            check(expected.getSuppressed().length == 1 && expected.getSuppressed()[0] instanceof CompletionException);
        }
    }
}
