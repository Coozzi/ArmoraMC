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

    private static void drains() {
        var order = new java.util.ArrayList<Integer>();
        try (var batch = WorldFlush.open(true, true, false)) {
            batch.beginDeferredDrains();
            check(WorldFlush.deferringDrain() == (WorldFlush.CHUNKS_FIRST ? batch : null));
            batch.deferDrain(() -> order.add(1));
            batch.deferDrain(() -> order.add(2));
            batch.endDeferredDrains();
            check(WorldFlush.deferringDrain() == null && order.isEmpty());
            batch.runDrains();
            check(order.equals(java.util.List.of(1, 2)));
            batch.runDrains();
            check(order.size() == 2);
        }
        // A failing drain must not stop later worlds, and close runs drains left behind by an exception.
        try (var batch = WorldFlush.open(true, true, false)) {
            batch.beginDeferredDrains();
            batch.deferDrain(() -> { throw new IllegalStateException(); });
            batch.deferDrain(() -> order.add(3));
            throw new IllegalArgumentException();
        } catch (IllegalArgumentException expected) {
            check(order.contains(3) && expected.getSuppressed().length == 1
                && expected.getSuppressed()[0] instanceof IllegalStateException);
        }
        check(WorldFlush.deferringDrain() == null);
    }

    public static void main(String[] args) throws Exception {
        check(WorldFlush.open(false, true, false) == null);
        check(WorldFlush.open(true, false, false) == null);
        check(WorldFlush.open(true, true, true) == null);
        check(WorldFlush.DEFER == (WorldFlush.ENABLED || WorldFlush.EARLY || WorldFlush.CHUNKS_FIRST));
        check(WorldFlush.deferringDrain() == null);
        if (!WorldFlush.DEFER && !WorldFlush.TRACK) {
            check(WorldFlush.open(true, true, false) == null);
            return;
        }
        try (var batch = WorldFlush.open(true, true, false)) {
            check(batch.early() == WorldFlush.EARLY);
            check(WorldFlush.current() == (WorldFlush.TRACK ? batch : null));
            if (WorldFlush.TRACK) {
                batch.dataWritten(java.util.List.of("minecraft:global_probe"));
                batch.globalDone();
                batch.dataWritten(java.util.List.of("minecraft:world_probe", "minecraft:world_probe"));
                batch.loopDone(System.nanoTime(), WorldFlush.threadCpu(), 4, 2, 1, 0);
            }
            batch.globalDone();
            long start = System.nanoTime();
            batch.submit(CompletableFuture.completedFuture(null));
            batch.dataDone(start, WorldFlush.threadCpu());
        }
        if (WorldFlush.TRACK) {
            long[] first = WorldFlush.lastSample();
            check(first[1] == 1 && first[0] == (WorldFlush.CHUNKS_FIRST ? 3 : WorldFlush.EARLY ? 2 : WorldFlush.ENABLED ? 1 : 0));
            check(first.length == 22 && WorldFlush.current() == null);
            check(first[20] >= 0 && first[21] >= 0);
            check(first[12] == 4 && first[13] == 2 && first[14] == 1 && first[16] == 1 && first[17] == 2);
            check(WorldFlush.written().get("world minecraft:world_probe") == 2L);
            first[1] = 99;
            check(WorldFlush.lastSample()[1] == 1);
        }
        if (WorldFlush.DEFER || WorldFlush.TRACK) drains();
        if (!WorldFlush.DEFER) {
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
