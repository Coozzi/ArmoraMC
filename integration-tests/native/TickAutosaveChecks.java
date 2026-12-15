package org.mcserver.acceleration;

import java.util.ArrayList;
import java.util.List;

public final class TickAutosaveChecks {
    private static final long PERIOD = 50_000_000L;
    private long now;
    private final TickAutosave scheduler = new TickAutosave(() -> now);

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private void run(long remaining, TickAutosave.World... worlds) {
        scheduler.begin();
        try {
            for (var world : worlds) check(scheduler.enqueue(world));
            scheduler.drain(now + remaining, PERIOD);
        } finally {
            scheduler.clear();
        }
    }

    private void fairness() {
        List<String> order = new ArrayList<>();
        List<String> winners = new ArrayList<>();
        TickAutosave.World[] worlds = new TickAutosave.World[3];
        for (int i = 0; i < worlds.length; i++) {
            String id = "world" + i;
            worlds[i] = budget -> {
                order.add(id);
                if (budget.admit(0)) {
                    winners.add(id);
                    now += 5_000_000L;
                    budget.completed(true);
                }
            };
        }
        check(!scheduler.enqueue(worlds[0]));
        for (int i = 0; i < 3; i++) run(PERIOD, worlds[0], worlds[1], worlds[1], worlds[2]);
        check(order.size() == 9 && winners.equals(List.of("world0", "world1", "world2")));
        check(scheduler.status().equals("windows=3 deferred=6 catchup=0 scans=3 saves=3 overruns=0 peakDelay=0 workNs=15000000"));
    }

    private void deadline() {
        for (long remaining : new long[] {-1, 0, 5_000_000L, 5_049_999L}) {
            run(remaining, b -> check(!b.admit(19)));
        }
        run(5_050_000L, b -> {
            check(b.admit(0));
            now += 50_000L;
            b.completed(false);
            check(!b.admit(0));
        });
        run(-1, b -> {
            check(b.admit(20));
            now += 10_000L;
            b.completed(true);
            check(!b.admit(19));
        });
        check(scheduler.status().contains("catchup=1 scans=2 saves=1 overruns=0 peakDelay=20"));
        run(PERIOD, b -> {
            check(b.admit(1));
            now += 7_000_000L;
            b.completed(true);
            check(!b.admit(1));
        });
        check(scheduler.status().contains("overruns=1 "));
        run(5_999_999L, b -> check(!b.admit(0)));
        run(6_000_000L, b -> check(b.admit(0)));
    }

    private void lifecycle() {
        var stale = new TickAutosave.World() {
            public void saveDue(TickAutosave budget) { throw new AssertionError("stale world"); }
        };
        scheduler.begin();
        scheduler.enqueue(stale);
        scheduler.clear();
        run(PERIOD);
        try {
            run(PERIOD, b -> { throw new IllegalStateException("world callback"); }, stale);
            throw new AssertionError("exception lost");
        } catch (IllegalStateException expected) {
            check(!scheduler.enqueue(stale));
        }
        now = Long.MAX_VALUE - 1_000_000L;
        run(PERIOD, b -> {
            check(!b.enqueue(stale));
            check(b.admit(0));
            now += 5_000_000L;
            b.completed(false);
            check(!b.admit(1));
        });
        scheduler.begin();
        scheduler.enqueue(b -> {
            check(b.admit(0));
            now += 2_500_000L;
            b.completed(false);
            check(!b.admit(0));
        });
        scheduler.drain(now + PERIOD, PERIOD / 2);
        scheduler.clear();
    }

    public static void main(String[] args) {
        new TickAutosaveChecks().fairness();
        new TickAutosaveChecks().deadline();
        new TickAutosaveChecks().lifecycle();
        System.out.println("PASS tick deadline, shared slice, rotation, catch-up, overrun and cleanup");
    }
}
