package org.mcserver.acceleration;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

/** ABI and startup checks for CI without the server jar. */
public final class NativeGrowthFfmChecks {
    private static void invalid(Runnable call) {
        try {
            call.run();
            throw new AssertionError("invalid geometry accepted");
        } catch (IllegalArgumentException expected) {
            // Must fail before the downcall.
        }
    }

    public static void main(String[] args) {
        Path file = Path.of(args[0]);
        NativeLibrary lib = new NativeLibrary(file, args[1]);
        if (!lib.hasGrowth()) throw new AssertionError("missing growth symbol");
        long[] src = new long[256], snapshot = new long[256];
        long[] got = new long[342], expected = new long[342];
        int[] ids = new int[16], order = new int[16], mapping = new int[16];
        invalid(() -> lib.grow4(new long[255], got, ids));
        invalid(() -> lib.grow4(src, new long[343], ids));
        invalid(() -> lib.grow4(src, got, new int[15]));

        NativeEngine engine = new NativeEngine();
        engine.start(NativeEngine.Mode.NATIVE, file, args[1], 1);
        if (engine.growthMode() != NativeEngine.Mode.NATIVE) throw new AssertionError(engine.status());
        Random random = new Random(0x439521);
        for (int pass = 0; pass < 10_000; ++pass) {
            Arrays.fill(src, 0);
            Arrays.fill(expected, 0);
            Arrays.fill(mapping, -1);
            Arrays.fill(got, -1);
            int count = 0;
            int limit = 1 + pass % 16;
            for (int i = 0; i < 4096; ++i) {
                int oldId = 15 - random.nextInt(limit);
                if (mapping[oldId] < 0) {
                    order[count] = oldId;
                    mapping[oldId] = count++;
                }
                src[i / 16] |= (long) oldId << (4 * (i % 16));
                expected[i / 12] |= (long) mapping[oldId] << (5 * (i % 12));
            }
            System.arraycopy(src, 0, snapshot, 0, 256);
            if (engine.grow4(src, got, ids) != count || !Arrays.equals(src, snapshot)
                || !Arrays.equals(got, expected) || Arrays.mismatch(ids, 0, count, order, 0, count) >= 0)
                throw new AssertionError("growth mismatch at pass " + pass);
        }
        if (engine.growthCalls() != 10_000) throw new AssertionError(engine.status());
        System.out.println("PASS NativeGrowthFfmChecks " + args[1] + " 10000 cases");
    }
}
