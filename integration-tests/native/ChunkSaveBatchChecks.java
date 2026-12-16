package org.mcserver.acceleration;

public final class ChunkSaveBatchChecks {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        boolean active = args[0].equals("batch");
        check(ChunkSaveBatch.COALESCE == active);
        check(ChunkSaveBatch.TRACK == !args[0].equals("off"));
        var first = new ChunkSaveBatch();
        var other = new ChunkSaveBatch();
        check(first.delay(0) == 0);
        first.dirty(42);
        check(other.delay(42) == 0);
        check(first.delay(42) == (active ? 2 : 0));
        check(first.delay(42) == 0);
        check(first.delay(43) == 0);
        first.cleared();
        first.dirty(100);
        check(first.delay(101) == (active ? 1 : 0));
        first.dirty(200);
        check(first.delay(202) == 0);
        first.dirty(300);
        first.cleared();
        check(first.delay(301) == 0);
        first.dirty(Integer.MAX_VALUE);
        check(first.delay(Integer.MIN_VALUE) == (active ? 1 : 0));
        first.dirty(30);
        check(first.delay(29) == 0);
        first.snapshot(1);
        other.snapshot(1);
        first.snapshot(6);
        first.snapshot(12);
        other.snapshot(1);
        ChunkSaveBatch.encoded();
        ChunkSaveBatch.written();
        check(ChunkSaveBatch.status().equals((active ? "batch" : "observe")
            + " snapshots=5 repeats=2 recent=3 delayed=" + (active ? 3 : 0) + " encodes=1 writes=1"));
        System.out.println("PASS chunk save batching " + args[0]);
    }
}
