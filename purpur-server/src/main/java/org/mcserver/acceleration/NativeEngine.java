package org.mcserver.acceleration;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.logging.Logger;

public final class NativeEngine {
    public enum Mode { OFF, SHADOW, NATIVE }
    private static final Logger LOG = Logger.getLogger("ArmoraMC");
    public static final NativeEngine INSTANCE = new NativeEngine();
    private final AtomicReference<Mode> mode = new AtomicReference<>(Mode.OFF);
    private final LongAdder eligible = new LongAdder(), calls = new LongAdder(), nanos = new LongAdder();
    private final LongAdder fallback = new LongAdder(), mismatch = new LongAdder();
    private final LongAdder readouts = new LongAdder();
    private final LongAdder growths = new LongAdder();
    private final LongAdder blockCounts = new LongAdder();
    private static final ThreadLocal<VerifyBuffers> VERIFY = ThreadLocal.withInitial(VerifyBuffers::new);
    private static final class VerifyBuffers {
        final int[] counts = new int[16];
        final short[] coords = new short[4096];
    }
    private volatile NativeLibrary library;
    private boolean initialized;

    public synchronized void start(Mode requested, Path file, String kernel, int abi) {
        if (initialized) return;
        initialized = true;
        if (requested == Mode.OFF) return;
        try {
            if (abi != NativeLibrary.ABI) throw new IllegalStateException("Configured ABI mismatch");
            NativeLibrary candidate = new NativeLibrary(file, kernel);
            int[] sample = new int[4096];
            Arrays.setAll(sample, i -> i & 15);
            long[] result = candidate.pack(sample);
            for (long word : result) {
                if (word != 0xfedcba9876543210L) throw new IllegalStateException("Self test failed");
            }
            if (Boolean.getBoolean("armoramc.nativeReadout") && candidate.hasReadout()) {
                Arrays.fill(result, 0x0123456789abcdefL);
                int[] ids = new int[16];
                int[] output = new int[4096];
                if (candidate.readout4(result, output, ids, 0) != 16 || !Arrays.equals(output, sample))
                    throw new IllegalStateException("Readout self test failed");
                for (int i = 0; i < 16; i++) {
                    if (ids[i] != 15 - i) throw new IllegalStateException("Readout order failed");
                }
            }
            if (Boolean.getBoolean("armoramc.nativePaletteGrowth") && candidate.hasGrowth()) {
                Arrays.fill(result, 0x0123456789abcdefL);
                int[] order = new int[16];
                long[] words = new long[342], expected = new long[342];
                for (int i = 0; i < sample.length; ++i) expected[i / 12] |= (long) sample[i] << (5 * (i % 12));
                if (candidate.grow4(result, words, order) != 16 || !Arrays.equals(words, expected))
                    throw new IllegalStateException("Growth self test failed");
                for (int i = 0; i < 16; ++i)
                    if (order[i] != 15 - i) throw new IllegalStateException("Growth order failed");
            }
            if (Boolean.getBoolean("armoramc.nativeBlockCount") && candidate.hasBlockCount()) {
                selfTestCount4(candidate);
            }
            library = candidate;
            mode.set(requested);
        } catch (RuntimeException | LinkageError e) {
            fallback.increment();
            LOG.warning("Native startup failed, using Java: " + e);
        }
        LOG.info(status());
    }

    private static void selfTestCount4(NativeLibrary candidate) {
        long[] words = new long[256];
        for (int i = 0; i < 128; i++) words[i] = 0x1111111111111111L * (i & 15);
        for (int i = 128; i < 255; i++) words[i] = 0xfedcba9876543210L;
        words[255] = 9L << 60;
        for (int rtMask : new int[]{0, (1 << 9) | (1 << 15)}) {
            int[] expCounts = new int[16];
            short[] expCoords = new short[4096];
            int expRt = 0;
            for (int wi = 0; wi < 256; wi++) {
                long w = words[wi];
                for (int j = 0; j < 16; j++) {
                    int id = (int) ((w >>> (j * 4)) & 15);
                    expCounts[id]++;
                    if (((rtMask >>> id) & 1) != 0) {
                        expCoords[expRt++] = (short) ((id << 12) | (wi * 16 + j));
                    }
                }
            }
            int[] gotCounts = new int[16];
            short[] gotCoords = new short[4096];
            int gotRt = candidate.count4(words, rtMask, gotCounts, gotCoords);
            if (gotRt != expRt || !Arrays.equals(gotCounts, expCounts)
                || (expRt > 0 && Arrays.mismatch(gotCoords, 0, expRt, expCoords, 0, expRt) >= 0)) {
                throw new IllegalStateException("Block count self test failed for rtMask=" + rtMask);
            }
        }
    }

    public long blockCountCalls() {
        return blockCounts.sum();
    }

    // Returns 0..4096 on NATIVE success, -2 to request SHADOW verification after Java runs, -1 for Java fallback.
    public int count4(long[] raw, int rtMask, int[] counts, short[] rtCoords) {
        Mode current = mode.get();
        NativeLibrary lib = library;
        if (current == Mode.OFF || lib == null || !lib.hasBlockCount()) return -1;
        if (current == Mode.SHADOW) return -2;
        try {
            int rtCount = lib.count4(raw, rtMask, counts, rtCoords);
            if (rtCount >= 0) {
                blockCounts.increment();
                return rtCount;
            }
        } catch (RuntimeException | LinkageError e) {
            disable("block count failed: " + e);
        }
        fallback.increment();
        return -1;
    }

    public void verifyCount4(long[] raw, int rtMask, int[] javaCounts, short[] javaTaggedCoords, int javaRtCount) {
        if (mode.get() != Mode.SHADOW) return;
        NativeLibrary lib = library;
        if (lib == null || !lib.hasBlockCount()) return;
        VerifyBuffers vb = VERIFY.get();
        try {
            int nativeRt = lib.count4(raw, rtMask, vb.counts, vb.coords);
            if (nativeRt < 0) {
                fallback.increment();
                return;
            }
            if (nativeRt != javaRtCount
                || Arrays.mismatch(vb.counts, 0, 16, javaCounts, 0, 16) >= 0
                || (javaRtCount > 0 && Arrays.mismatch(vb.coords, 0, javaRtCount, javaTaggedCoords, 0, javaRtCount) >= 0)) {
                mismatch.increment();
                disable("shadow block count mismatch");
                return;
            }
            blockCounts.increment();
        } catch (RuntimeException | LinkageError e) {
            fallback.increment();
            disable("shadow block count failed: " + e);
        }
    }

    Mode growthMode() {
        Mode current = mode.get();
        return current != Mode.OFF && library.hasGrowth() ? current : Mode.OFF;
    }

    int grow4(long[] raw, long[] words, int[] order) {
        try {
            int count = library.grow4(raw, words, order);
            if (count > 0 && mode.get() != Mode.OFF) {
                growths.increment();
                return count;
            }
        } catch (RuntimeException | LinkageError e) {
            disable("palette growth failed: " + e);
        }
        fallback.increment();
        return 0;
    }

    void growthMismatch() {
        mismatch.increment();
        fallback.increment();
        disable("shadow palette growth mismatch");
    }

    public long growthCalls() { return growths.sum(); }

    // Zero selects the unchanged Java readout, -1 requests verification after Java runs.
    public int readout4(long[] raw, int[] output, int[] mapping, int javaCount) {
        Mode current = mode.get();
        if (current == Mode.OFF || !library.hasReadout()) return 0;
        if (current == Mode.SHADOW && javaCount == 0) return -1;
        try {
            int count = library.readout4(raw, output, mapping, javaCount);
            if (count > 0) {
                readouts.increment();
                return count;
            }
            if (count < 0) {
                mismatch.increment();
                disable("shadow readout mismatch");
            }
        } catch (RuntimeException | LinkageError e) {
            disable("readout failed: " + e);
        }
        fallback.increment();
        return 0;
    }

    // Called only on the existing Moonrise repack path, never for the direct-copy path.
    public long[] repack(int bits, int size, int[] input, Supplier<long[]> original) {
        if (bits != 4 || size != 4096 || input.length != 4096) return original.get();
        eligible.increment();
        Mode current = mode.get();
        if (current == Mode.OFF) return original.get();
        long[] result;
        long start = System.nanoTime();
        try {
            result = library.pack(input);
        } catch (RuntimeException | LinkageError e) {
            disable("call failed: " + e);
            result = null;
        } finally {
            calls.increment();
            nanos.add(System.nanoTime() - start);
        }
        if (result == null || mode.get() == Mode.OFF) {
            fallback.increment();
            return original.get();
        }
        if (current == Mode.NATIVE) return result;
        long[] java = original.get();
        int index = Arrays.mismatch(result, java);
        if (index >= 0) {
            mismatch.increment();
            fallback.increment();
            disable("shadow mismatch at word " + index);
        }
        return java;
    }

    private void disable(String reason) {
        if (mode.getAndSet(Mode.OFF) != Mode.OFF)
            LOG.severe("ArmoraMC native disabled for this run: " + reason);
    }

    public String status() {
        NativeLibrary lib = library;
        return "mode=" + mode.get() + " kernel=" + (lib == null ? "none" : lib.kernel)
            + " eligible=" + eligible.sum() + " calls=" + calls.sum() + " nativeNs=" + nanos.sum()
            + " fallback=" + fallback.sum() + " mismatch=" + mismatch.sum()
            + " bufferBytes=" + (lib == null ? 0 : lib.allocatedBytes()) + " readouts=" + readouts.sum();
    }
}
