package org.mcserver.test;

import java.time.Instant;

/** Verify clipping of JFR pauses at the start and end of a tick. */
public final class SaveTraceChecks {
    private static void check(long start, long end, long expected) {
        Instant base = Instant.EPOCH;
        long value = SaveTrace.overlap(base.plusNanos(10), base.plusNanos(110),
                base.plusNanos(start), base.plusNanos(end));
        if (value != expected) throw new AssertionError("Expected " + expected + ", got " + value);
    }

    public static void main(String[] args) {
        check(1, 8, 0);
        check(1, 10, 0);
        check(110, 150, 0);
        check(0, 16, 6);
        check(105, 120, 5);
        check(10, 110, 100);
        check(0, 200, 100);
        check(11, 90, 79);
        System.out.println("PASS tick and pause overlap checks");
    }
}
