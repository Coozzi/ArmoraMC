package org.mcserver.acceleration;

import java.util.Arrays;

public final class PostFlushBudgetChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("post-flush window");
    }

    public static void main(String[] args) {
        PostFlushBudget budget = new PostFlushBudget();
        check(!budget.beginTick());
        budget.afterFlush(false, false, 49_999_999L);
        check(!budget.beginTick());
        budget.afterFlush(false, false, 50_000_000L);
        check(!budget.overBudget(1_999_999L));
        check(budget.overBudget(2_000_000L) == PostFlushBudget.ENABLED);
        for (int i = 0; i < 20; ++i) {
            check(budget.beginTick());
            if (i == 10) budget.afterFlush(false, false, 100_000_000L);
            budget.record(8, 4, i == 3, i + 1);
        }
        check(!budget.beginTick());
        check(Arrays.equals(budget.snapshot(), PostFlushBudget.TRACK
            ? new long[] {1, 20, 80, 1, 210, 20, 8} : new long[] {1, 0, 0, 0, 0, 0, 0}));
        if (PostFlushBudget.TRACK) {
            budget.resetMeasurements();
            check(Arrays.equals(budget.snapshot(), new long[7]));
        }
        budget.afterFlush(false, false, 100_000_000L);
        check(budget.beginTick());
        budget.afterFlush(true, false, Long.MAX_VALUE);
        check(!budget.beginTick());
        budget.afterFlush(false, true, Long.MAX_VALUE);
        check(!budget.beginTick());
        System.out.println("PASS PostFlushBudget enabled=" + PostFlushBudget.ENABLED);
    }
}
