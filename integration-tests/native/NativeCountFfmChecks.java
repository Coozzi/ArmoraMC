package org.mcserver.acceleration;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Standalone FFM geometry, block-count differential, engine and concurrency checks for mc_count_palette4. */
public final class NativeCountFfmChecks {
    private static final Pattern STATUS = Pattern.compile(
            "^mode=\\w+ kernel=\\w+ eligible=\\d+ calls=\\d+ nativeNs=\\d+ fallback=\\d+ mismatch=\\d+ bufferBytes=\\d+ readouts=\\d+$");

    private NativeCountFfmChecks() {
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** Pure-Java reference: per-ID counts plus ascending tagged coordinates (id << 12) | voxel index. */
    private static int referenceCount(long[] raw, int rtMask, int[] counts, short[] rtCoords) {
        Arrays.fill(counts, 0);
        int written = 0;
        for (int wi = 0; wi < 256; wi++) {
            long word = raw[wi];
            for (int j = 0; j < 16; j++) {
                int id = (int) ((word >>> (j * 4)) & 15);
                counts[id]++;
                if (((rtMask >>> id) & 1) != 0) {
                    rtCoords[written++] = (short) ((id << 12) | (wi * 16 + j));
                }
            }
        }
        return written;
    }

    private static void verifyAgainstReference(NativeLibrary library, long[] raw, int rtMask, String label) {
        int[] expectedCounts = new int[16];
        short[] expectedCoords = new short[4096];
        int expectedRt = referenceCount(raw, rtMask, expectedCounts, expectedCoords);
        int[] counts = new int[16];
        short[] coords = new short[4096];
        int rt = library.count4(raw, rtMask, counts, coords);
        check(rt == expectedRt, label + ": rtCount " + rt + " expected " + expectedRt);
        check(Arrays.equals(counts, expectedCounts), label + ": counts mismatch");
        if (expectedRt > 0) {
            check(Arrays.mismatch(coords, 0, expectedRt, expectedCoords, 0, expectedRt) < 0,
                    label + ": rtCoords mismatch");
        }
    }

    private static void checkInvalidArguments(NativeLibrary library) {
        long[] raw = new long[256];
        int[] counts = new int[16];
        short[] coords = new short[4096];
        long[] shortRaw = new long[255];
        int[] shortCounts = new int[15];
        try {
            library.count4(shortRaw, 0, counts, coords);
            throw new AssertionError("raw.length != 256 accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            library.count4(raw, 0, shortCounts, coords);
            throw new AssertionError("counts.length < 16 accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            library.count4(raw, 1, counts, new short[4095]);
            throw new AssertionError("short rtCoords accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            library.count4(raw, -1, counts, coords);
            throw new AssertionError("rtMask = -1 accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            library.count4(raw, 0x10000, counts, coords);
            throw new AssertionError("rtMask = 0x10000 accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    private static long[] uniformSection(int id) {
        long[] raw = new long[256];
        Arrays.fill(raw, 0x1111111111111111L * id);
        return raw;
    }

    private static void checkGeometry() {
        check(NativeBufferPool.BYTES == 18432, "BYTES != 18432");
        NativeBufferPool pool = new NativeBufferPool();
        check(pool.allocatedBytes() == NativeBufferPool.LIMIT * NativeBufferPool.BYTES, "allocatedBytes mismatch");
        NativeBufferPool.Buffers buffers = pool.borrow();
        check(buffers != null, "borrow returned null");
        check(buffers.countOut().byteSize() == 64, "borrowed countOut != 64 bytes");
        check(buffers.coordsOut().byteSize() == 8192, "borrowed coordsOut != 8192 bytes");
        check(buffers.input().byteSize() == 16384, "input != 16384 bytes");
        check(buffers.output().byteSize() == 2048, "output != 2048 bytes");
        pool.release(buffers);
    }

    private static void checkLibraryDifferentials(NativeLibrary library) {
        check(library.hasBlockCount(), "library lacks mc_count_palette4");
        for (int id = 0; id < 16; id++) {
            long[] raw = uniformSection(id);
            for (int rtMask : new int[] {0, 1 << id, 0xFFFF}) {
                verifyAgainstReference(library, raw, rtMask, "uniform " + id + " mask " + rtMask);
            }
        }
        long[] alternating = new long[256];
        Arrays.setAll(alternating, i -> (i & 1) == 0 ? 0x0f0f0f0f0f0f0f0fL : 0xfedcba9876543210L);
        for (int rtMask : new int[] {0, (1 << 9) | (1 << 15), 1 << 14, 0xFFFF}) {
            verifyAgainstReference(library, alternating, rtMask, "alternating mask " + rtMask);
        }
        long[] singleBit = new long[256];
        Arrays.fill(singleBit, 1L << 4);
        verifyAgainstReference(library, singleBit, 1 << 1, "single-bit mask 1<<1");
        long[] multiBit = new long[256];
        for (int i = 0; i < 256; i++) {
            multiBit[i] = (1L << (i & 15)) | (3L << ((i * 5) & 12));
        }
        verifyAgainstReference(library, multiBit, (1 << 2) | (1 << 7) | (1 << 13), "multi-bit mask");
        verifyAgainstReference(library, multiBit, 0xFFFF, "multi-bit full mask");
        Random random = new Random(0x5EEDL);
        for (int section = 0; section < 1000; section++) {
            long[] raw = new long[256];
            for (int i = 0; i < 256; i++) raw[i] = random.nextLong();
            if (section % 5 == 0) {
                Arrays.fill(raw, random.nextLong(16) * 0x1111111111111111L);
            }
            int choice = section % 4;
            int rtMask = choice == 0 ? 0
                    : choice == 1 ? 1 << random.nextInt(16)
                    : choice == 2 ? (1 << random.nextInt(16)) | (1 << random.nextInt(16))
                    : 0xFFFF;
            verifyAgainstReference(library, raw, rtMask, "random section " + section + " mask " + rtMask);
        }
    }

    private static void checkNativeEngine(Path file, String kernel) {
        NativeEngine engine = new NativeEngine();
        engine.start(NativeEngine.Mode.NATIVE, file, kernel, 1);
        long[] raw = uniformSection(5);
        int[] counts = new int[16];
        short[] coords = new short[4096];
        long before = engine.blockCountCalls();
        int rt = engine.count4(raw, 1 << 5, counts, coords);
        check(rt == 4096, "NATIVE count4 rtCount " + rt);
        check(engine.blockCountCalls() == before + 1, "blockCountCalls did not increment cleanly");
        check(STATUS.matcher(engine.status()).matches(), "status format: " + engine.status());
        check(engine.status().startsWith("mode=NATIVE kernel=" + kernel + " "), "NATIVE status: " + engine.status());
    }

    private static void checkShadowEngine(Path file, String kernel) {
        NativeEngine engine = new NativeEngine();
        engine.start(NativeEngine.Mode.SHADOW, file, kernel, 1);
        long[] raw = uniformSection(9);
        int[] counts = new int[16];
        short[] coords = new short[4096];
        int expectedRt = referenceCount(raw, 0xFFFF, counts, coords);
        check(expectedRt == 4096, "shadow reference rtCount " + expectedRt);
        long before = engine.blockCountCalls();
        check(engine.count4(raw, 0xFFFF, new int[16], new short[4096]) == -2, "SHADOW count4 must defer");
        engine.verifyCount4(raw, 0xFFFF, counts, coords, expectedRt);
        check(engine.blockCountCalls() == before + 1, "SHADOW verify did not count");
        check(engine.status().startsWith("mode=SHADOW kernel=" + kernel + " "), "SHADOW status: " + engine.status());
        check(engine.status().contains("mismatch=0 "), "SHADOW mismatch before latch: " + engine.status());
        int[] wrongCounts = counts.clone();
        wrongCounts[0]++;
        engine.verifyCount4(raw, 0xFFFF, wrongCounts, coords, expectedRt);
        check(engine.status().startsWith("mode=OFF "), "count mismatch did not latch OFF: " + engine.status());
        check(engine.status().contains("mismatch=1 "), "count mismatch counter: " + engine.status());

        NativeEngine shadowB = new NativeEngine();
        shadowB.start(NativeEngine.Mode.SHADOW, file, kernel, 1);
        int[] matching = new int[16];
        short[] matchingCoords = new short[4096];
        int matchingRt = referenceCount(raw, 0xFFFF, matching, matchingCoords);
        short[] wrongCoords = matchingCoords.clone();
        wrongCoords[0] = (short) ((wrongCoords[0] & 0xF000) | ((wrongCoords[0] + 1) & 0xFFF));
        shadowB.verifyCount4(raw, 0xFFFF, matching, wrongCoords, matchingRt);
        check(shadowB.status().startsWith("mode=OFF "), "coord mismatch did not latch OFF: " + shadowB.status());
        check(shadowB.status().contains("mismatch=1 "), "coord mismatch counter: " + shadowB.status());
    }

    private static void checkConcurrent(NativeLibrary library) throws InterruptedException {
        int threads = 4, sections = 100;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger completed = new AtomicInteger();
        Throwable[] failures = new Throwable[threads];
        for (int t = 0; t < threads; t++) {
            int id = t;
            new Thread(() -> {
                try {
                    start.await();
                    Random random = new Random(0xC0FFEE + id);
                    int[] expectedCounts = new int[16];
                    short[] expectedCoords = new short[4096];
                    int[] counts = new int[16];
                    short[] coords = new short[4096];
                    for (int s = 0; s < sections; s++) {
                        long[] raw = new long[256];
                        for (int i = 0; i < 256; i++) raw[i] = random.nextLong();
                        int rtMask = s % 3 == 0 ? 0xFFFF : s % 3 == 1 ? 1 << random.nextInt(16) : 0;
                        int rt = library.count4(raw, rtMask, counts, coords);
                        if (rt == -1) continue; // valid pool-busy fallback on small CPU runners
                        int expectedRt = referenceCount(raw, rtMask, expectedCounts, expectedCoords);
                        String label = "thread " + id + " section " + s;
                        check(rt == expectedRt, label + ": rtCount " + rt + " expected " + expectedRt);
                        check(Arrays.equals(counts, expectedCounts), label + ": counts mismatch");
                        if (expectedRt > 0) {
                            check(Arrays.mismatch(coords, 0, expectedRt, expectedCoords, 0, expectedRt) < 0,
                                    label + ": rtCoords mismatch");
                        }
                        completed.incrementAndGet();
                    }
                } catch (Throwable failure) {
                    failures[id] = failure;
                } finally {
                    done.countDown();
                }
            }, "count-check-" + t).start();
        }
        start.countDown();
        check(done.await(120, java.util.concurrent.TimeUnit.SECONDS), "concurrent checks timed out");
        for (Throwable failure : failures) {
            check(failure == null, "concurrent failure: " + failure);
        }
        check(completed.get() > 0, "no concurrent count4 calls completed");
    }

    public static void main(String[] args) {
        if (args.length < 2) {
            throw new IllegalArgumentException("usage: NativeCountFfmChecks <library> <scalar|neon|auto>");
        }
        Path file = Path.of(args[0]);
        String kernel = args[1];
        check(kernel.equals("scalar") || kernel.equals("neon") || kernel.equals("auto"), "unknown kernel " + kernel);
        checkGeometry();
        NativeLibrary library = new NativeLibrary(file, kernel);
        checkLibraryDifferentials(library);
        checkInvalidArguments(library);
        checkNativeEngine(file, kernel);
        checkShadowEngine(file, kernel);
        try {
            checkConcurrent(library);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
        System.out.println("PASS NativeCountFfmChecks kernel=" + kernel + " library=" + file.getFileName());
    }
}
