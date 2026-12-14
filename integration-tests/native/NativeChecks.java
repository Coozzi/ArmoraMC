package org.mcserver.acceleration;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import net.minecraft.util.SimpleBitStorage;

public final class NativeChecks {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    static long[] javaPack(int[] input) {
        return new SimpleBitStorage(4, 4096, input).getRaw();
    }
    static void checkBatches(NativeLibrary lib, int seed, int count) {
        Random random = new Random(seed);
        int[] input = new int[4096];
        for (int i = 0; i < count; i++) {
            if (i < 2) Arrays.fill(input, i * 15);
            else if (i == 2) Arrays.setAll(input, j -> j & 15);
            else Arrays.setAll(input, j -> random.nextInt(16));
            long[] actual = lib.pack(input);
            check(Arrays.equals(actual, javaPack(input)), "Java mismatch at " + i);
            int[] decoded = new int[4096];
            new SimpleBitStorage(4, 4096, actual).unpack(decoded);
            check(Arrays.equals(decoded, input), "round trip " + i);
        }
    }

    static void checkPoolCapacity() throws Exception {
        NativeBufferPool pool = new NativeBufferPool();
        var held = new NativeBufferPool.Buffers[NativeBufferPool.LIMIT];
        try (var workers = Executors.newFixedThreadPool(NativeBufferPool.LIMIT)) {
            var tasks = IntStream.range(0, NativeBufferPool.LIMIT)
                .mapToObj(i -> workers.submit(pool::borrow)).toList();
            for (int i = 0; i < held.length; i++) {
                held[i] = tasks.get(i).get();
                check(held[i] != null, "concurrent pool startup exhausted early");
            }
        }
        check(pool.borrow() == null, "pool exceeded capacity");
        pool.release(held[0]);
        var returned = pool.borrow();
        check(returned == held[0], "released slot not reused");
        pool.release(returned);
        for (int i = 1; i < held.length; i++) pool.release(held[i]);
        check(pool.allocatedBytes() == NativeBufferPool.LIMIT * NativeBufferPool.BYTES, "pool allocation bound");
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        String kernel = args[1];
        var lib = new NativeLibrary(file, kernel);
        checkPoolCapacity();
        checkBatches(lib, 2662, 10003);
        int[] zeroes = new int[4096];
        long[] detached = lib.pack(zeroes);
        int[] ones = new int[4096];
        Arrays.fill(ones, 1);
        lib.pack(ones);
        check(Arrays.equals(detached, javaPack(zeroes)), "output array was pooled");
        try (var pool = Executors.newFixedThreadPool(Math.min(4, NativeBufferPool.LIMIT))) {
            var tasks = IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> checkBatches(lib, i, 100))).toList();
            for (Future<?> task : tasks) task.get();
        }
        check(lib.allocatedBytes() <= NativeBufferPool.LIMIT * NativeBufferPool.BYTES, "memory bound");
        NativeEngine engine = new NativeEngine();
        int[] input = new int[4096];
        long[] expected = javaPack(input);
        engine.start(NativeEngine.Mode.SHADOW, file, kernel, 1);
        check(engine.repack(4, 4096, input, () -> expected) == expected, "shadow returned native data");
        check(engine.repack(5, 4096, input, () -> expected) == expected, "unsupported");
        check(engine.status().contains("calls=1 "), engine.status());
        long[] wrong = new long[256];
        wrong[42] = 1;
        check(engine.repack(4, 4096, input, () -> wrong) == wrong, "failed to retain Java");
        check(engine.status().contains("mismatch=1 ") && engine.status().contains("mode=OFF"), engine.status());
        engine.repack(4, 4096, input, () -> wrong);
        check(engine.status().contains("calls=2 "), "not latched");
        for (int abi : new int[]{1, 2}) {
            NativeEngine failed = new NativeEngine();
            failed.start(NativeEngine.Mode.NATIVE, abi == 2 ? file : file.resolveSibling("absent.so"), kernel, abi);
            check(failed.status().contains("mode=OFF"), "failed open");
        }
        NativeEngine active = new NativeEngine();
        active.start(NativeEngine.Mode.NATIVE, file, kernel, 1);
        check(Arrays.equals(expected, active.repack(4, 4096, input, () -> {throw new AssertionError();})), "native");
        input[4095] = -1;
        check(active.repack(4, 4096, input, () -> expected) == expected, "range rejection");
        check(active.status().contains("mode=OFF"), active.status());
        System.out.println("PASS Java/FFM " + kernel + ": 10000 seeded + edge, concurrency, fallback");
    }
}
