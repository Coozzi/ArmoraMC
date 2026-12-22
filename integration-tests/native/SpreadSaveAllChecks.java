package org.mcserver.acceleration;

public final class SpreadSaveAllChecks {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        // A flushing save never queues, and a non-flush one queues only with the switch on.
        check(SpreadSaveAll.open(true) == null);
        check(!SpreadSaveAll.requested());
        try (SpreadSaveAll.Scope scope = SpreadSaveAll.open(false)) {
            check((scope != null) == SpreadSaveAll.ENABLED);
            check(SpreadSaveAll.requested() == SpreadSaveAll.ENABLED);
            if (scope != null) {
                // Plugin code inside the save runs unqueued, and the save resumes queueing after it.
                try (SpreadSaveAll.Scope paused = SpreadSaveAll.pause()) {
                    check(paused != null && !SpreadSaveAll.requested());
                    check(SpreadSaveAll.pause() == null);
                }
                check(SpreadSaveAll.requested());
                scope.close();
                scope.close();
                check(!SpreadSaveAll.requested());
            }
        }
        check(!SpreadSaveAll.requested());
        check(SpreadSaveAll.pause() == null);

        // The minimum per tick finishes the queue by its last tick, and the last tick takes the rest.
        for (int remaining = 0; remaining <= 1000; remaining += 7) {
            for (int ticks = 1; ticks <= 120; ticks++) {
                int left = remaining;
                for (int t = ticks; t >= 1; t--) {
                    int min = SpreadSaveAll.minimum(left, t);
                    check(min >= 0 && min <= left);
                    left -= min;
                }
                check(left == 0);
            }
        }
        check(SpreadSaveAll.minimum(5, 0) == 5);
        check(SpreadSaveAll.minimum(Integer.MAX_VALUE, 2) > 0);

        // The time budget is shared within one server tick and renews on the next.
        check(SpreadSaveAll.allowance(10L) == SpreadSaveAll.BUDGET_NS);
        SpreadSaveAll.spent(10L, 1_000L, 3, false);
        check(SpreadSaveAll.allowance(10L) == SpreadSaveAll.BUDGET_NS - 1_000L);
        SpreadSaveAll.spent(10L, 500L, 2, true);
        check(SpreadSaveAll.allowance(10L) == SpreadSaveAll.BUDGET_NS - 1_500L);
        check(SpreadSaveAll.allowance(11L) == SpreadSaveAll.BUDGET_NS);
        check(SpreadSaveAll.status().contains("drained=5 forced=1"));
        // Player saves use the same budget, and need the main switch.
        SpreadSaveAll.spentPlayers(12L, 2_000L, 4);
        check(SpreadSaveAll.allowance(12L) == SpreadSaveAll.BUDGET_NS - 2_000L);
        check(SpreadSaveAll.status().contains("drained=5 forced=1") && SpreadSaveAll.status().endsWith(" players=4"));
        check(SpreadSaveAll.PLAYERS == (SpreadSaveAll.ENABLED && Boolean.getBoolean("armoramc.spreadSaveAllPlayers")));

        check(SpreadSaveAll.BUDGET_NS >= 250_000L && SpreadSaveAll.BUDGET_NS <= 40_000_000L);
        check(SpreadSaveAll.MAX_TICKS >= 1 && SpreadSaveAll.MAX_TICKS <= 1200);
    }
}
