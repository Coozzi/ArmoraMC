package org.mcserver.acceleration;

import java.util.Random;

public final class AdaptiveAutosaveChecks {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        check(AdaptiveAutosave.utilization(-1, -1, 10, 2) == -1);
        check(AdaptiveAutosave.utilization(1, 2, 10, 2) == -1);
        check(AdaptiveAutosave.utilization(10, 0, 0, 1) == -1);
        check(AdaptiveAutosave.utilization(8, 0, 10, 2) == 0.4);
        check(AdaptiveAutosave.utilization(12, 0, 10, 1) == 1);
        var a = new AdaptiveAutosave();
        check(a.decide(1, 0, 10, 50, 50, 10, 1) == 0);
        check(a.decide(2, -1, 10, 50, 50, 10, 1) == -1);
        check(a.decide(3, 1, 10, 50, 50, 10, 1) == 1);
        check(a.decide(4, 8, -1, 50, 50, 10, 1) == 8);
        check(a.decide(5, 8, 0, 39, 50, 7, -1) == 8);
        check(a.decide(6, 8, 0, 40, 50, 0, 0) == 4);
        check(a.decide(6, 8, 0, 40, 50, 0, 0) == 4);
        check(a.decide(7, 8, 1, 1, 50, 8, 0) == 2);
        check(a.decide(8, 8, 2, 1, 50, 0, 0.8) == 1);
        check(a.decide(12, 8, 6, 1, 50, 0, 0) == 1);
        check(a.decide(13, 8, 7, 1, 50, 0, 0) == 2);
        check(a.decide(14, 8, 19, 49, 50, 9, 1) == 1);
        check(a.decide(15, 8, 20, 49, 50, 9, 1) == 8);
        check(a.status().equals("decisions=8 limited=6 catchup=1 tickBusy=3 ioBusy=3 cpuBusy=3 peakTasks=9 peakDelay=20 cap=8"));
        check(a.decide(16, 3, 0, 0, 50, 0, 0) == 3);
        check(a.decide(17, 3, 0, 16, 20, 0, 0) == 1);
        check(a.decide(37, 24, 0, 0, 50, 0, 0) == 24);
        var random = new Random(42);
        for (int tick = 38; tick < 100038; ++tick) {
            int maximum = 1 + random.nextInt(100);
            int delay = random.nextInt(26);
            int limit = a.decide(tick, maximum, delay, random.nextInt(60), 50, random.nextInt(34), random.nextDouble());
            check(limit >= 1 && limit <= maximum);
            if (delay >= 20) check(limit == maximum);
        }
        System.out.println("PASS adaptive autosave pressure, recovery, CPU sampling math and 100000 cap checks");
    }
}
