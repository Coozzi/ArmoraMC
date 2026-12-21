package org.mcserver.acceleration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** One forced, non-closing save on the server thread. Only private compressed bytes cross threads. */
public final class FileFlush implements AutoCloseable {
    private static final boolean STAGE = Boolean.getBoolean("armoramc.stageFileFlush");
    private static final boolean PARALLEL = Boolean.getBoolean("armoramc.parallelRegionForce");
    private static final boolean TRACK = Boolean.getBoolean("armoramc.trackFileFlush");
    public static final boolean FAST_JSON = Boolean.getBoolean("armoramc.fastPlayerJson");
    public static final boolean TRACK_JSON = Boolean.getBoolean("armoramc.trackPlayerJson");
    private static final ThreadLocal<FileFlush> CURRENT = new ThreadLocal<>();
    private static final int LIMIT = 256 * 1024;
    private static volatile long[] last;
    private static volatile long[] lastJson;
    private final long[] json = TRACK_JSON ? new long[8] : null;
    private final FileFlush previous = CURRENT.get();
    private final long started = TRACK ? System.nanoTime() : 0;
    private long playerStart;
    private long players, playerData, levelData, forceTime, forces, staged, joins, pairs;
    private int phase;
    private CompletableFuture<Path> pending;
    private Consumer<Path> replace;

    private FileFlush() {
        CURRENT.set(this);
    }

    public static FileFlush open(boolean flush, boolean force) {
        return (STAGE || PARALLEL || TRACK || FAST_JSON || TRACK_JSON) && flush && force ? new FileFlush() : null;
    }

    public static boolean playerJson() {
        var scope = (FAST_JSON || TRACK_JSON) ? CURRENT.get() : null;
        return scope != null && scope.phase == 0;
    }

    public static void jsonSaved(boolean stats, long start, long encoding, boolean optimized) {
        if (!TRACK_JSON) return;
        long elapsed = System.nanoTime() - start;
        long[] totals = CURRENT.get().json;
        int offset = stats ? 0 : 4;
        totals[offset] += encoding;
        totals[offset + 1] += elapsed - encoding;
        if (optimized) totals[offset + 2]++;
        totals[offset + 3]++;
    }

    public static long[] lastJsonSample() {
        long[] sample = lastJson;
        return sample == null ? null : sample.clone();
    }

    public static long start() {
        return TRACK && CURRENT.get() != null ? System.nanoTime() : 0;
    }

    public static void recorded(long start, boolean player) {
        if (start == 0) return;
        var scope = CURRENT.get();
        if (player) scope.playerData += System.nanoTime() - start;
        else scope.levelData += System.nanoTime() - start;
    }

    public static boolean measureOrPair() {
        var scope = (PARALLEL || TRACK) ? CURRENT.get() : null;
        return scope != null && scope.phase == 2;
    }

    @FunctionalInterface
    public interface Force<T> {
        void run(T file) throws IOException;
    }

    private static <T> IOException lane(List<T> files, Force<T> force, int first, int stride) {
        IOException failure = null;
        for (int i = first; i < files.size(); i += stride) {
            try {
                force.run(files.get(i));
            } catch (IOException error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        return failure;
    }

    /** Caller holds the region cache lock. Only force the channels, never call back into the cache. */
    public static <T> void forceRegions(List<T> files, Force<T> force) throws IOException {
        var scope = CURRENT.get();
        long start = start();
        try {
            IOException failure;
            if (PARALLEL && files.size() > 1) {
                scope.pairs++;
                var odd = CompletableFuture.supplyAsync(() -> lane(files, force, 1, 2), Thread::startVirtualThread);
                IOException other;
                try {
                    failure = lane(files, force, 0, 2);
                } finally {
                    other = odd.join();
                }
                if (failure == null) failure = other;
                else if (other != null && other != failure) failure.addSuppressed(other);
            } else {
                failure = lane(files, force, 0, 1);
            }
            if (failure != null) throw failure;
        } finally {
            if (TRACK) {
                scope.forceTime += System.nanoTime() - start;
                scope.forces += files.size();
            }
        }
    }

    @FunctionalInterface
    public interface Encoder {
        void write(OutputStream out) throws IOException;
    }

    private static final class TooLarge extends IOException {}

    public static boolean canStage(boolean player) {
        var scope = STAGE ? CURRENT.get() : null;
        return scope != null && scope.phase == (player ? 0 : 1) && scope.pending == null;
    }

    /** Return false for the caller's original synchronous writer. */
    public static boolean stage(boolean player, Path dir, String prefix, Encoder encoder,
                                Consumer<Path> replace, Executor executor) throws IOException {
        if (!canStage(player)) return false;
        var scope = CURRENT.get();
        var bytes = new ByteArrayOutputStream(8192);
        try {
            encoder.write(new OutputStream() {
                @Override public void write(int b) throws IOException {
                    if (bytes.size() >= LIMIT) throw new TooLarge();
                    bytes.write(b);
                }
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    if (len > LIMIT - bytes.size()) throw new TooLarge();
                    bytes.write(b, off, len);
                }
            });
        } catch (TooLarge overflow) {
            return false;
        }
        byte[] data = bytes.toByteArray();
        try {
            scope.pending = CompletableFuture.supplyAsync(() -> writeTemp(dir, prefix, data), executor);
        } catch (RejectedExecutionException rejected) {
            return false;
        }
        scope.replace = replace;
        scope.staged++;
        return true;
    }

    private static Path writeTemp(Path dir, String prefix, byte[] data) {
        try {
            Path temp = Files.createTempFile(dir, prefix, ".dat");
            try {
                return Files.write(temp, data, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            } catch (IOException failure) {
                try { Files.deleteIfExists(temp); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        } catch (IOException failure) {
            throw new CompletionException(failure);
        }
    }

    private void finish() {
        if (pending == null) return;
        long start = TRACK ? System.nanoTime() : 0;
        try {
            replace.accept(pending.join());
        } finally {
            pending = null;
            replace = null;
            if (TRACK) joins += System.nanoTime() - start;
        }
    }

    public static void playerDone() {
        var scope = STAGE ? CURRENT.get() : null;
        if (scope != null && scope.phase == 0) scope.finish();
    }

    /** Start the player-pass timer here instead of at open when other work precedes the player pass. */
    public void beginPlayers() {
        if (TRACK) playerStart = System.nanoTime();
    }

    public void playersDone() {
        finish();
        if (TRACK) players = System.nanoTime() - (playerStart != 0 ? playerStart : started);
        phase = 1;
    }

    public static void globalDone() {
        var scope = (STAGE || PARALLEL || TRACK) ? CURRENT.get() : null;
        if (scope != null && scope.phase == 1) {
            scope.finish();
            scope.phase = 2;
        }
    }

    @Override public void close() {
        try {
            finish();
            if (TRACK) last = new long[] {players, playerData, levelData, forceTime, forces, staged, joins, pairs};
            if (TRACK_JSON) lastJson = json;
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    public static long[] lastSample() {
        long[] sample = last;
        return sample == null ? null : sample.clone();
    }
}
