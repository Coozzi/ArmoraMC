package org.mcserver.acceleration;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.logging.Logger;

public final class NativeEngine {
    public enum Mode { OFF, SHADOW, NATIVE }
    private static final Logger LOG = Logger.getLogger("MCServer");
    public static final NativeEngine INSTANCE = new NativeEngine();
    private final AtomicReference<Mode> mode = new AtomicReference<>(Mode.OFF);
    private final LongAdder eligible = new LongAdder(), calls = new LongAdder(), nanos = new LongAdder();
    private final LongAdder fallback = new LongAdder(), mismatch = new LongAdder();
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
            library = candidate;
            mode.set(requested);
        } catch (RuntimeException | LinkageError e) {
            fallback.increment();
            LOG.warning("Native startup failed, using Java: " + e);
        }
        LOG.info(status());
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
            LOG.severe("MCServer native disabled for this run: " + reason);
    }

    public String status() {
        NativeLibrary lib = library;
        return "mode=" + mode.get() + " kernel=" + (lib == null ? "none" : lib.kernel)
            + " eligible=" + eligible.sum() + " calls=" + calls.sum() + " nativeNs=" + nanos.sum()
            + " fallback=" + fallback.sum() + " mismatch=" + mismatch.sum()
            + " bufferBytes=" + (lib == null ? 0 : lib.allocatedBytes());
    }
}
