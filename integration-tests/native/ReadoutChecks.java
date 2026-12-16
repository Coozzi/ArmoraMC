package org.mcserver.acceleration;

import ca.spottedleaf.moonrise.patches.bitstorage.PaletteReadoutCache;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.Palette;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Random;

/** Standalone differential checks and readout microbenchmark; run in separate JVMs per flag. */
public final class ReadoutChecks {
    private static volatile long blackhole;
    private static final int SIZE = 4096;
    private static final Object[] STATES = new Object[8192];
    private static final Palette<?> PALETTE = (Palette<?>)Proxy.newProxyInstance(
        Palette.class.getClassLoader(), new Class<?>[]{Palette.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getSize" -> STATES.length;
            case "valueFor" -> STATES[(Integer)args[0]];
            case "toString" -> "ReadoutChecksPalette";
            default -> throw new UnsupportedOperationException(method.getName());
        });
    static { for (int i = 0; i < STATES.length; ++i) STATES[i] = new State(i); }
    private record State(int id) {}
    private record Corpus(String name, SimpleBitStorage[] samples) {}

    public static void main(String[] args) {
        boolean quick = Arrays.asList(args).contains("--quick");
        boolean fourBitOnly = Arrays.asList(args).contains("--four-bit-only");
        long seed = 0x5EEDC0DEL;
        Random random = new Random(seed);
        PaletteReadoutCache cache = new PaletteReadoutCache();
        long checks = correctness(cache, random, quick ? 10000 : 25000, fourBitOnly);
        // Keep timed data independent of the number and widths of correctness cases.
        Corpus[] corpora = corpora(new Random(seed));
        if (Arrays.asList(args).contains("--steady")) {
            sustained(cache, corpora, checks);
            return;
        }
        int warmup = quick ? 120 : 6000;
        int iterations = quick ? 500 : 2500;
        for (Corpus c : corpora) {
            for (int i = 0; i < warmup; i++) blackhole += runOne(cache, c.samples[i % c.samples.length]);
        }
        System.out.print("{\"seed\":" + seed + ",\"checks\":" + checks + ",\"fourBitOnly\":" + fourBitOnly
                + ",\"uniformReadoutEnabled\":" + !Boolean.getBoolean("armoramc.disableUniformReadout") + ",\"nsPerReadout\":{");
        for (int ci = 0; ci < corpora.length; ci++) {
            Corpus c = corpora[ci];
            long start = System.nanoTime();
            long n = (long)iterations * c.samples.length;
            for (int i = 0; i < n; i++) blackhole += runOne(cache, c.samples[i % c.samples.length]);
            long elapsed = System.nanoTime() - start;
            System.out.print((ci == 0 ? "" : ",") + "\"" + c.name + "\":" + (elapsed / (double)n));
        }
        System.out.println("},\"sink\":" + blackhole + "}");
    }

    // Rotate corpus order and keep each sample to distinguish short JIT or
    // host scheduling stalls from a repeated regression in a specific kernel.
    private static void sustained(PaletteReadoutCache cache, Corpus[] corpora, long checks) {
        int calls = 20000;
        long[][] elapsed = new long[corpora.length][9];
        for (int round = 0; round < 15; ++round) {
            for (int slot = 0; slot < corpora.length; ++slot) {
                int index = (round + slot) % corpora.length;
                var samples = corpora[index].samples;
                long start = System.nanoTime();
                for (int i = 0; i < calls; ++i)
                    blackhole += runOne(cache, samples[i % samples.length]);
                long nanos = System.nanoTime() - start;
                if (round >= 6) elapsed[index][round - 6] = nanos;
            }
        }
        System.out.print("{\"checks\":" + checks + ",\"calls\":" + calls + ",\"sink\":" + blackhole);
        for (int i = 0; i < corpora.length; ++i)
            System.out.print(",\"" + corpora[i].name + "\":" + Arrays.toString(elapsed[i]));
        System.out.println("}");
    }

    private static long correctness(PaletteReadoutCache cache, Random random, int cases, boolean fourBitOnly) {
        long checks = 0;
        // At least 10,000 full-size 4-bit cases: word-uniform runs, ordered repeats, mixed and dense.
        for (int c = 0; c < cases; c++) {
            int[] x = new int[SIZE];
            switch (c & 3) {
                case 0 -> { // each 16-value packed word is uniform; values vary across adjacent words
                    for (int w = 0; w < SIZE / 16; w++) Arrays.fill(x, w * 16, w * 16 + 16, (w / 7 + c / 4) & 15);
                }
                case 1 -> { // first-use ordering and repeated words
                    int[] word = {5, 5, 2, 2, 9, 9, 5, 5, 0, 0, 12, 12, 2, 2, 9, 9};
                    for (int i = 0; i < SIZE; i++) x[i] = word[i & 15];
                }
                case 2 -> {
                    Arrays.fill(x, 0);
                    for (int i = 0; i < SIZE; i += 37) x[i] = 1 + random.nextInt(15);
                    for (int i = 13; i < SIZE; i += 113) x[i] = random.nextInt(16);
                }
                default -> { for (int i = 0; i < SIZE; i++) x[i] = random.nextInt(16); }
            }
            check(cache, x, 4); checks++;
        }
        if (fourBitOnly) return checks;
        // Singletons with nonzero fill, then smaller/partial and non-4-bit values.
        for (int bits = 1; bits <= 12; bits++) {
            int[] singleton = new int[1]; singleton[0] = (1 << bits) - 1;
            check(cache, singleton, bits); checks++;
        }
        for (int c = 0; c < 200; c++) {
            int bits = 1 + random.nextInt(12), size = 1 + random.nextInt(1023);
            int mask = (1 << bits) - 1;
            int[] x = new int[size];
            for (int i = 0; i < size; i++) x[i] = random.nextInt(mask + 1);
            check(cache, x, bits); checks++;
        }
        // Alternating low/high bit domains forces reuse and clearing of both mapping implementations.
        for (int c = 0; c < 200; c++) {
            int bits = (c & 1) == 0 ? 13 : 4;
            int[] x = new int[SIZE];
            for (int i = 0; i < SIZE; i++) x[i] = random.nextInt(1 << bits);
            check(cache, x, bits); checks++;
        }
        return checks;
    }

    private static void check(PaletteReadoutCache cache, int[] values, int bits) {
        SimpleBitStorage src = new SimpleBitStorage(bits, values.length, values);
        int[] expected = new int[values.length];
        Object[] entries = new Object[values.length];
        int[] mapping = new int[STATES.length]; Arrays.fill(mapping, -1);
        int count = 0;
        for (int i = 0; i < values.length; i++) {
            int id = values[i];
            int mapped = mapping[id];
            if (mapped < 0) { mapped = count; mapping[id] = count; entries[count++] = STATES[id]; }
            expected[i] = mapped;
        }
        long[] raw = src.getRaw().clone();
        if (!cache.readout(src, PALETTE)) throw new AssertionError("readout declined supported storage");
        if (!Arrays.equals(expected, 0, expected.length, cache.reEncoded, 0, expected.length)) throw new AssertionError("reEncoded active prefix mismatch");
        if (cache.newPaletteCount != count) throw new AssertionError("palette count mismatch");
        for (int i = 0; i < count; i++) if (cache.newPalette[i] != entries[i]) throw new AssertionError("palette identity/order mismatch");
        for (int i = 0; i < raw.length; i++) if (cache.copyCache[i] != raw[i]) throw new AssertionError("copyCache mismatch");
    }

    private static Corpus[] corpora(Random r) {
        int[][] sparse = new int[8][SIZE], runs = new int[8][SIZE], dense = new int[8][SIZE];
        for (int c = 0; c < 8; c++) {
            for (int j = 0; j < 24; j++) sparse[c][r.nextInt(SIZE)] = 1 + r.nextInt(15);
            int id = 1 + c;
            for (int i = 0; i < SIZE; i++) {
                if ((i & 255) == 0) id = 1 + r.nextInt(15);
                runs[c][i] = id;
                dense[c][i] = r.nextInt(16);
            }
        }
        return new Corpus[]{corpus("sparse", sparse), corpus("uniformRuns", runs), corpus("denseRandom", dense)};
    }
    private static Corpus corpus(String name, int[][] values) {
        SimpleBitStorage[] samples = new SimpleBitStorage[values.length];
        for (int i = 0; i < values.length; i++) samples[i] = new SimpleBitStorage(4, values[i].length, values[i]);
        return new Corpus(name, samples);
    }
    private static long runOne(PaletteReadoutCache cache, SimpleBitStorage storage) {
        if (!cache.readout(storage, PALETTE)) throw new AssertionError();
        return cache.newPaletteCount * 31L + cache.reEncoded[SIZE - 1] + cache.copyCache[0];
    }
}
