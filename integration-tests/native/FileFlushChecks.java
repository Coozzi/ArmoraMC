package org.mcserver.acceleration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

public final class FileFlushChecks {
    private static void check(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        boolean stage = Boolean.getBoolean("armoramc.stageFileFlush");
        boolean pair = Boolean.getBoolean("armoramc.parallelRegionForce");
        boolean track = Boolean.getBoolean("armoramc.trackFileFlush");
        check(FileFlush.open(false, true) == null && FileFlush.open(true, false) == null);
        check(!FileFlush.canStage(true) && !FileFlush.measureOrPair());
        if (!(stage || pair || track)) {
            check(FileFlush.open(true, true) == null);
            return;
        }
        Path dir = Files.createTempDirectory("file-flush-check");
        var committed = new AtomicReference<Path>();
        Thread main = Thread.currentThread();
        try (var scope = FileFlush.open(true, true)) {
            check(!FileFlush.canStage(false) && !FileFlush.measureOrPair());
            check(!FileFlush.stage(true, dir, "big", out -> out.write(new byte[262145]), committed::set, Runnable::run));
            check(!FileFlush.stage(true, dir, "rejected", out -> out.write(0), committed::set,
                    task -> { throw new RejectedExecutionException(); }));
            byte[] input = {42};
            check(FileFlush.stage(true, dir, "player", out -> out.write(input), path -> {
                check(Thread.currentThread() == main);
                committed.set(path);
            }, Thread::startVirtualThread) == stage);
            input[0] = 1;
            check(committed.get() == null && !FileFlush.canStage(true));
            FileFlush.playerDone();
            if (stage) {
                check(Files.readAllBytes(committed.get())[0] == 42);
                Files.delete(committed.getAndSet(null));
            }
            scope.playersDone();
            check(!FileFlush.canStage(true) && FileFlush.canStage(false) == stage);
            check(FileFlush.stage(false, dir, "level", out -> out.write(5), committed::set, Runnable::run) == stage);
            check(committed.get() == null);
            FileFlush.globalDone();
            if (stage) {
                check(Files.readAllBytes(committed.get())[0] == 5);
                Files.delete(committed.getAndSet(null));
            }
            check(FileFlush.measureOrPair() == (track || pair));
            if (FileFlush.measureOrPair()) {
                var seen = new AtomicIntegerArray(5);
                try {
                    FileFlush.forceRegions(List.of(0, 1, 2, 3, 4), i -> {
                        seen.incrementAndGet(i);
                        check((Thread.currentThread() != main) == (pair && i % 2 == 1));
                        if (i < 2) throw new IOException("test " + i);
                    });
                    throw new AssertionError();
                } catch (IOException expected) {
                    check(expected.getSuppressed().length == 1);
                }
                for (int i = 0; i < 5; i++) check(seen.get(i) == 1);
            }
        }
        check(!FileFlush.canStage(true) && !FileFlush.measureOrPair());
        if (track) {
            var counters = FileFlush.lastSample();
            check(counters[4] == 5 && counters[5] == (stage ? 2 : 0) && counters[7] == (pair ? 1 : 0));
        }
        if (stage) {
            try (var scope = FileFlush.open(true, true)) {
                check(FileFlush.stage(true, dir, "unwind", out -> out.write(9), committed::set, Thread::startVirtualThread));
                throw new IOException("test");
            } catch (IOException expected) {
                check(Files.readAllBytes(committed.get())[0] == 9);
                Files.delete(committed.getAndSet(null));
            }
            boolean failed = false;
            try (var scope = FileFlush.open(true, true)) {
                check(FileFlush.stage(true, dir.resolve("missing"), "error", out -> out.write(7), committed::set, Runnable::run));
            } catch (CompletionException expected) {
                check(expected.getCause() instanceof IOException && committed.get() == null);
                failed = true;
            }
            check(failed && !FileFlush.canStage(true));
        }
        Files.delete(dir);
    }
}
