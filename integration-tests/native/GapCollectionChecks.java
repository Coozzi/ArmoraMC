package org.mcserver.acceleration;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Random;

/**
 * Runs short ticks that allocate next to a busy worker thread, without and with the call after each tick, and counts the cleanups
 * that start inside ticks and between them. With G1 and the switch nearly all must start between ticks. There may be at most a third
 * more of them, also in a heap that is nearly full, where the area for new objects lasts for a few ticks and a single large tick
 * could empty it. The first ticks and ticks without free time must start none. Without the switch or G1 nothing may be enabled.
 * Run it with a small fixed heap: -Xms256m -Xmx256m.
 */
public final class GapCollectionChecks {
    private static final long TICK = 35_000_000L;
    private static final long WORK = 8_000_000L;
    private static final byte[][] LIVE = new byte[40_000][];
    private static byte[][] ballast;
    private static int at;
    private static volatile byte[] last;

    private static void allocate(final Random random, final int arrays) {
        for (int i = 0; i < arrays; i++) {
            final byte[] made = new byte[1000];
            if (random.nextInt(12) == 0) synchronized (LIVE) { LIVE[at++ % LIVE.length] = made; } else last = made;
        }
    }

    /** The short pauses of concurrent marking count under another name with G1. They start at any time and cannot be moved. */
    private static long collections() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().filter(collector -> !collector.getName().equals("G1 Concurrent GC"))
            .mapToLong(GarbageCollectorMXBean::getCollectionCount).sum();
    }

    /** Returns the cleanups inside the ticks and those between them. The first quarter of the ticks does not count. One of 50 ticks is a large one. */
    private static int[] run(final boolean call, final int arrays, final int large) throws InterruptedException {
        final Random random = new Random(1);
        final int ticks = 400;
        final int[] found = new int[2];
        long next = System.nanoTime();
        for (int tick = 0; tick < ticks; tick++) {
            next += TICK;
            final long before = collections(), start = System.nanoTime();
            allocate(random, arrays + random.nextInt(arrays));
            if (tick % 50 == 10) for (int i = 0; i < large; i++) last = new byte[1000];
            while (System.nanoTime() - start < WORK) Thread.onSpinWait();
            final long after = collections();
            if (call) GapCollections.afterTick(next);
            final long left = next - System.nanoTime();
            if (left > 0) Thread.sleep(left / 1_000_000L, (int) (left % 1_000_000L));
            if (tick < ticks / 4) continue;
            found[0] += (int) (after - before);
            found[1] += (int) (collections() - after);
        }
        return found;
    }

    private static void compare(final String name, final int arrays, final int large, final boolean between) throws InterruptedException {
        final int[] off = run(false, arrays, large), on = run(true, arrays, large);
        final int without = off[0] + off[1], with = on[0] + on[1];
        System.out.println(name + ": without " + off[0] + " inside and " + off[1] + " between, with " + on[0] + " inside and " + on[1] + " between");
        if (without < 10) throw new AssertionError("too few cleanups to judge");
        if (between && on[0] * 8 > on[1]) throw new AssertionError("too many cleanups inside ticks");
        if (with > without + without / 3 + 2) throw new AssertionError("too many cleanups");
    }

    public static void main(final String[] args) throws Exception {
        final boolean expected = Boolean.parseBoolean(args[0]);
        if (GapCollections.ENABLED != expected) throw new AssertionError("enabled=" + GapCollections.ENABLED);
        if (expected) {
            final Thread worker = new Thread(() -> {
                final Random random = new Random(2);
                while (true) {
                    allocate(random, 700 + random.nextInt(900));
                    try { Thread.sleep(10); } catch (final InterruptedException e) { return; }
                }
            });
            worker.setDaemon(true);
            // The startup of a server fills much of the area for new objects before the first tick.
            final var eden = ManagementFactory.getMemoryPoolMXBeans().stream().filter(p -> p.getName().contains("Eden")).findFirst().orElseThrow();
            while (eden.getUsage().getUsed() < eden.getUsage().getCommitted() * 0.6) last = new byte[100_000];
            final long begin = collections();
            for (int i = 0; i < 5; i++) GapCollections.afterTick(System.nanoTime() + TICK);
            if (collections() != begin) throw new AssertionError("the first ticks started " + (collections() - begin) + " cleanups");
            worker.start();
            compare("much room", 2500, 0, true);
            // Ticks that end too late have no free time. A cleanup would only add to the delay.
            int late = 0;
            for (int tick = 0; tick < 400; tick++) {
                allocate(new Random(tick), 2500);
                final long before = collections();
                GapCollections.afterTick(System.nanoTime() - 1);
                late += (int) (collections() - before);
            }
            System.out.println("no free time: " + late + " started");
            if (late > 1) throw new AssertionError("started a cleanup without free time");
            ballast = new byte[300][400_000];
            compare("nearly full", 1500, 20_000, false);
            if (ballast.length != 300) throw new AssertionError();
        }
        System.out.println("PASS GapCollectionChecks enabled=" + expected);
    }
}
