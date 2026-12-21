package org.mcserver.acceleration;

import java.util.Arrays;

/** Run once without properties and once for each explicit switch combination. */
public final class FlushPriorityChecks {
    public static void main(String[] args) {
        boolean enabled = Boolean.parseBoolean(args[0]);
        boolean track = Boolean.parseBoolean(args[1]);
        boolean taper = enabled && args.length > 2 && Boolean.parseBoolean(args[2]);
        if (FlushPriority.ENABLED != enabled || FlushPriority.TRACK != track || FlushPriority.TAPER != taper) {
            throw new AssertionError("Wrong flush options");
        }
        for (int mask = 0; mask < 8; mask++) {
            boolean lean = FlushPriority.leanSnapshot((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0);
            if (lean != (mask == 1 && Boolean.getBoolean("armoramc.leanSnapshot")))
                throw new AssertionError("Unexpected snapshot policy for " + mask);
            int threshold = FlushPriority.drainThreshold((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0);
            if (threshold != (mask == 1 && Boolean.getBoolean("armoramc.shortFlushWindow") ? 32 : 100))
                throw new AssertionError("Unexpected drain threshold for " + mask);
            boolean high = FlushPriority.useHigh((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0);
            if (high != (enabled && mask == 1)) throw new AssertionError("Wrong priority for " + mask);
            for (int size : new int[] {0, 1, 2, 199, 200, 201, Integer.MAX_VALUE}) {
                int limit = FlushPriority.highLimit((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, size);
                int expected = high ? (taper ? size / 2 : size) : 0;
                if (limit != expected) throw new AssertionError("Priority limit " + mask + "/" + size);
            }
        }
        long[] initial = FlushPriority.counters();
        if (FlushPriority.TRACK) {
            if (FlushPriority.useHigh(true, false, false)) FlushPriority.submitted();
            FlushPriority.drained(System.nanoTime() - 1000, false);
            long[] partial = FlushPriority.counters();
            if (partial[1] < 1000 || partial[2] != 0) throw new AssertionError("Partial drain");
            FlushPriority.drained(System.nanoTime() - 1000, true);
        }
        long[] end = FlushPriority.counters();
        if (!Arrays.equals(initial, new long[3]) || end[0] != (enabled && track ? 1 : 0)
                || (track ? end[1] <= 0 || end[2] <= 0 : !Arrays.equals(initial, end))) {
            throw new AssertionError(Arrays.toString(end));
        }
    }
}
