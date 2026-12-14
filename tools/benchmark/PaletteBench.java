package org.mcserver.acceleration;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.util.SimpleBitStorage;

public final class PaletteBench {
    private static volatile long[] sink;

    public static void main(String[] args) {
        String variant = args[1];
        NativeEngine engine = new NativeEngine();
        if (!variant.equals("java")) {
            engine.start(NativeEngine.Mode.NATIVE, Path.of(args[0]), variant, NativeLibrary.ABI);
        }
        int[][] corpus = new int[128][4096];
        Random random = new Random(2662);
        for (int[] batch : corpus) Arrays.setAll(batch, j -> random.nextInt(16));
        double[] samples = new double[10];
        for (int iteration = -5; iteration < samples.length; iteration++) {
            long start = System.nanoTime(), elapsed;
            int count = 0;
            do {
                int[] batch = corpus[count++ & 127];
                sink = engine.repack(4, batch.length, batch, () -> new SimpleBitStorage(4, batch.length, batch).getRaw());
            } while ((elapsed = System.nanoTime() - start) < 1_000_000_000L);
            if (iteration >= 0) samples[iteration] = (double) elapsed / count;
        }
        if (!variant.equals("java") && (!engine.status().contains("mode=NATIVE") || !engine.status().contains("fallback=0 ")))
            throw new IllegalStateException(engine.status());
        Arrays.sort(samples);
        System.out.println((samples[4] + samples[5]) / 2);
    }
}
