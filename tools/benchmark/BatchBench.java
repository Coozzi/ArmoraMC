package org.mcserver.acceleration;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** Standalone FFM benchmark for per-section packing versus the native batch entry point. */
public final class BatchBench {
    private static final int SECTION_VALUES = 4096;
    private static final int SECTION_WORDS = 256;
    private static final int SECTIONS = 16;
    private static final int GUARD_WORDS = 8;
    private static final long GUARD = 0x6a09e667f3bcc909L;
    private static final long QUICK_MILLIS = 50;
    private static volatile long blackhole;

    private interface PackCall {
        int invoke(MemorySegment input, long inputCount, MemorySegment output, long outputCount);
    }

    private static final class NativeCalls implements AutoCloseable {
        final Arena arena = Arena.ofConfined();
        final MemorySegment input = arena.allocate((long) SECTION_VALUES * SECTIONS * Integer.BYTES, Integer.BYTES);
        final MemorySegment output = arena.allocate((long) (SECTION_WORDS * SECTIONS + 2 * GUARD_WORDS) * Long.BYTES, Long.BYTES);
        final MemorySegment outputData = output.asSlice((long) GUARD_WORDS * Long.BYTES);
        final MemorySegment[] inputSlices = new MemorySegment[SECTIONS];
        final MemorySegment[] outputSlices = new MemorySegment[SECTIONS];
        final PackCall single;
        final PackCall batch;

        NativeCalls(Path library) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup lookup = SymbolLookup.libraryLookup(library, arena);
            single = bind(linker, lookup, "mc_pack_palette4");
            batch = bind(linker, lookup, "mc_pack_palette4_batch");
            for (int s = 0; s < SECTIONS; s++) {
                inputSlices[s] = input.asSlice((long) s * SECTION_VALUES * Integer.BYTES,
                        (long) SECTION_VALUES * Integer.BYTES);
                outputSlices[s] = outputData.asSlice((long) s * SECTION_WORDS * Long.BYTES,
                        (long) SECTION_WORDS * Long.BYTES);
            }
            resetGuards();
        }

        private static PackCall bind(Linker linker, SymbolLookup lookup, String name) {
            var symbol = lookup.find(name).orElseThrow(() -> new IllegalStateException("Missing native symbol: " + name));
            var handle = linker.downcallHandle(symbol,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            return (in, inCount, out, outCount) -> {
                try {
                    return (int) handle.invokeExact(in, inCount, out, outCount);
                } catch (Throwable t) {
                    throw new RuntimeException("Native call failed", t);
                }
            };
        }

        void resetGuards() {
            for (int i = 0; i < GUARD_WORDS; i++) {
                output.setAtIndex(ValueLayout.JAVA_LONG, i, GUARD);
                output.setAtIndex(ValueLayout.JAVA_LONG, GUARD_WORDS + SECTION_WORDS * SECTIONS + i, GUARD);
            }
        }

        void checkGuards() {
            for (int i = 0; i < GUARD_WORDS; i++) {
                if (output.getAtIndex(ValueLayout.JAVA_LONG, i) != GUARD
                        || output.getAtIndex(ValueLayout.JAVA_LONG, GUARD_WORDS + SECTION_WORDS * SECTIONS + i) != GUARD)
                    throw new IllegalStateException("Native output overran its guarded slab");
            }
        }

        @Override public void close() { arena.close(); }
    }

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2 || (args.length == 2 && !args[1].equals("--quick"))) {
            throw new IllegalArgumentException("Usage: java --enable-native-access=ALL-UNNAMED -cp classes org.mcserver.acceleration.BatchBench ./libmc_native.so [--quick]");
        }
        boolean quick = args.length == 2;
        int durationMillis = quick ? (int) QUICK_MILLIS : 1000;
        int warmups = quick ? 1 : 5;
        int measured = quick ? 2 : 10;
        int[][][] corpus = createCorpus();

        try (NativeCalls nativeCalls = new NativeCalls(Path.of(args[0]))) {
            validate(nativeCalls, corpus);
            double[] singleSamples = new double[measured];
            double[] batchSamples = new double[measured];
            // Alternate both warmup and measurement order to reduce order and thermal bias.
            for (int i = 0; i < warmups; i++) {
                if ((i & 1) == 0) { runFor(nativeCalls, corpus, false, durationMillis); runFor(nativeCalls, corpus, true, durationMillis); }
                else { runFor(nativeCalls, corpus, true, durationMillis); runFor(nativeCalls, corpus, false, durationMillis); }
            }
            for (int i = 0; i < measured; i++) {
                double single, batch;
                if ((i & 1) == 0) {
                    single = runFor(nativeCalls, corpus, false, durationMillis);
                    batch = runFor(nativeCalls, corpus, true, durationMillis);
                } else {
                    batch = runFor(nativeCalls, corpus, true, durationMillis);
                    single = runFor(nativeCalls, corpus, false, durationMillis);
                }
                singleSamples[i] = single;
                batchSamples[i] = batch;
            }
            nativeCalls.checkGuards();
            System.out.printf(Locale.ROOT, "{\"sections\":%d,\"quick\":%s,\"single_ns_per_section\":%.3f,\"batch_ns_per_section\":%.3f,\"single_samples\":%s,\"batch_samples\":%s,\"checks\":{\"oracle\":\"passed\",\"invalid_tail_guard\":\"passed\",\"slab_guards\":\"passed\"}}%n",
                    SECTIONS, quick, median(singleSamples), median(batchSamples), json(singleSamples), json(batchSamples));
        }
    }

    private static int[][][] createCorpus() {
        int[][][] corpus = new int[64][SECTIONS][SECTION_VALUES];
        Random random = new Random(0x4d435342L);
        for (int[][] iteration : corpus)
            for (int[] section : iteration)
                for (int i = 0; i < section.length; i++) section[i] = random.nextInt() & 15;
        return corpus;
    }

    private static void validate(NativeCalls calls, int[][][] corpus) {
        int[][] source = corpus[7];
        int[][] copied = new int[SECTIONS][];
        long[][] expected = new long[SECTIONS][];
        for (int s = 0; s < SECTIONS; s++) {
            copied[s] = Arrays.copyOf(source[s], SECTION_VALUES);
            expected[s] = oracle(copied[s]);
            copyInput(calls.inputSlices[s], copied[s]);
        }
        calls.resetGuards();
        for (int s = 0; s < SECTIONS; s++) {
            if (calls.single.invoke(calls.inputSlices[s], SECTION_VALUES, calls.outputSlices[s], SECTION_WORDS) != 0)
                throw new IllegalStateException("mc_pack_palette4 validation failed at section " + s);
            checkOutput(calls.outputSlices[s], 0, expected[s], "single", s);
        }
        calls.resetGuards();
        if (calls.batch.invoke(calls.input, (long) SECTION_VALUES * SECTIONS, calls.outputData, (long) SECTION_WORDS * SECTIONS) != 0)
            throw new IllegalStateException("mc_pack_palette4_batch validation failed");
        for (int s = 0; s < SECTIONS; s++) checkOutput(calls.outputData, s * SECTION_WORDS, expected[s], "batch", s);
        calls.resetGuards();
        for (int i = 0; i < SECTION_WORDS * SECTIONS; i++)
            calls.outputData.setAtIndex(ValueLayout.JAVA_LONG, i, GUARD ^ i);
        int invalid = calls.batch.invoke(calls.input, (long) SECTION_VALUES * SECTIONS - 1,
                calls.outputData, (long) SECTION_WORDS * SECTIONS);
        calls.checkGuards();
        if (invalid != -1) throw new IllegalStateException("Batch invalid-tail status was " + invalid + ", expected -1");
        for (int i = 0; i < SECTION_WORDS * SECTIONS; i++)
            if (calls.outputData.getAtIndex(ValueLayout.JAVA_LONG, i) != (GUARD ^ i))
                throw new IllegalStateException("Invalid-tail call modified output at word " + i);
    }

    private static long[] oracle(int[] input) {
        long[] result = new long[SECTION_WORDS];
        for (int i = 0; i < input.length; i++) {
            int value = input[i];
            if ((value & ~15) != 0) throw new IllegalStateException("Corpus value outside palette4 range");
            result[i >>> 4] |= (long) value << ((i & 15) * 4);
        }
        return result;
    }

    private static void copyInput(MemorySegment destination, int[] source) {
        MemorySegment.copy(MemorySegment.ofArray(source), 0, destination, 0, (long) source.length * Integer.BYTES);
    }

    private static void copyOutput(MemorySegment source, long[] destination) {
        MemorySegment.copy(source, 0, MemorySegment.ofArray(destination), 0, (long) destination.length * Long.BYTES);
    }

    private static void checkOutput(MemorySegment output, int offset, long[] expected, String variant, int section) {
        for (int i = 0; i < expected.length; i++) {
            if (output.getAtIndex(ValueLayout.JAVA_LONG, (long) offset + i) != expected[i])
                throw new IllegalStateException(variant + " oracle mismatch at section " + section + ", word " + i);
        }
    }

    private static double runFor(NativeCalls calls, int[][][] corpus, boolean batch, int durationMillis) {
        long start = System.nanoTime();
        long deadline = start + durationMillis * 1_000_000L;
        long sections = 0, checksum = 0;
        int cursor = 0;
        do {
            int[][] source = corpus[cursor++ & (corpus.length - 1)];
            long[][] results = new long[SECTIONS][];
            for (int s = 0; s < SECTIONS; s++) {
                results[s] = new long[SECTION_WORDS];
                copyInput(calls.inputSlices[s], source[s]);
            }
            calls.resetGuards();
            if (batch) {
                requireSuccess(calls.batch.invoke(calls.input, (long) SECTION_VALUES * SECTIONS,
                        calls.outputData, (long) SECTION_WORDS * SECTIONS), "batch");
            } else {
                for (int s = 0; s < SECTIONS; s++)
                    requireSuccess(calls.single.invoke(calls.inputSlices[s], SECTION_VALUES, calls.outputSlices[s], SECTION_WORDS), "single");
            }
            calls.checkGuards();
            for (int s = 0; s < SECTIONS; s++) {
                copyOutput(calls.outputSlices[s], results[s]);
                checksum ^= results[s][(cursor + s) & (SECTION_WORDS - 1)];
            }
            sections += SECTIONS;
        } while (System.nanoTime() < deadline);
        blackhole = checksum;
        return (double) (System.nanoTime() - start) / sections;
    }

    private static void requireSuccess(int status, String variant) {
        if (status != 0) throw new IllegalStateException(variant + " native pack failed with status " + status);
    }

    private static double median(double[] samples) {
        double[] sorted = samples.clone();
        Arrays.sort(sorted);
        int middle = sorted.length / 2;
        return sorted.length % 2 == 0 ? (sorted[middle - 1] + sorted[middle]) / 2 : sorted[middle];
    }

    private static String json(double[] values) {
        return Arrays.toString(values);
    }
}
