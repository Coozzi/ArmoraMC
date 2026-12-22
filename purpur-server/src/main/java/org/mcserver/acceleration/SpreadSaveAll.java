package org.mcserver.acceleration;

/**
 * Opt-in: spread the chunk snapshots of a non-flush full save over the following ticks.
 *
 * <p>{@code save-all} without {@code flush}, the JSON-RPC save without flush and the autosave that runs
 * when an empty server pauses all copy every unsaved loaded chunk on the server thread in a single tick.
 * The writes were already asynchronous. With the switch on, those calls still save players and global
 * data at once, then queue each world's loaded chunk holders. Every tick the server snapshots queued
 * holders until the shared time budget is spent, but always enough of them to finish within the tick
 * limit. A holder that unloads first is saved by its unload. If saving is turned off before the queue
 * is empty, the rest is snapshotted on the next tick, as the command would have done. A flushing,
 * closing or emergency save, plugin calls to {@code World.save()} and shutdown still save every chunk
 * immediately, and drop any queue they cover, including a {@code World.save()} from a world save
 * listener. Closing a world without saving first completes its queue.
 *
 * <p>With {@link #PLAYERS} on as well, these calls also spread the player saves over the following ticks,
 * within the same tick limit. Each player is still saved synchronously on the server thread, so a save
 * is complete before the tick goes on. The time counts against the shared budget.
 */
public final class SpreadSaveAll {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.spreadSaveAll");
    /** Also spread the player saves. Has no effect without {@link #ENABLED}. */
    public static final boolean PLAYERS = ENABLED && Boolean.getBoolean("armoramc.spreadSaveAllPlayers");
    /** Snapshot time allowed per tick, shared by all worlds. */
    public static final long BUDGET_NS = 1000L * clamp(Long.getLong("armoramc.spreadSaveAllMicros", 4000L), 250L, 40_000L);
    /** Ticks a queued save may take at most. */
    public static final int MAX_TICKS = (int) clamp(Integer.getInteger("armoramc.spreadSaveAllTicks", 100), 1L, 1200L);

    // Server thread only.
    private static int depth;
    private static long budgetTick = Long.MIN_VALUE;
    private static long spentNs;
    private static long requests;
    private static long queued;
    private static long drained;
    private static long forced;
    private static long maxTickNs;
    private static long players;

    private SpreadSaveAll() {}

    private static long clamp(final long value, final long min, final long max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Opens a scope in which non-flush chunk passes are queued, or null when nothing changes. */
    public static Scope open(final boolean flush) {
        if (!ENABLED || flush) {
            return null;
        }
        ++depth;
        return new Scope(-1);
    }

    /** Suspends queueing while plugin code runs inside a queued save, or returns null when none is open. */
    public static Scope pause() {
        if (depth == 0) {
            return null;
        }
        final int saved = depth;
        depth = 0;
        return new Scope(saved);
    }

    /** Whether the current chunk pass should be queued instead of run. */
    public static boolean requested() {
        return depth > 0;
    }

    /** Records a queued world pass. */
    public static void queued(final int holders) {
        ++requests;
        queued += holders;
    }

    /** Holders to snapshot this tick at least, so the rest finishes within the remaining ticks. */
    public static int minimum(final int remaining, final int ticksLeft) {
        if (ticksLeft <= 1) {
            return remaining;
        }
        return (int) (((long) remaining + ticksLeft - 1) / ticksLeft);
    }

    /** Snapshot time still allowed in this server tick. */
    public static long allowance(final long tick) {
        if (tick != budgetTick) {
            budgetTick = tick;
            spentNs = 0L;
        }
        return BUDGET_NS - spentNs;
    }

    /** Records one world's drain in this server tick. */
    public static void spent(final long tick, final long ns, final int holders, final boolean all) {
        if (tick != budgetTick) {
            budgetTick = tick;
            spentNs = 0L;
        }
        spentNs += ns;
        drained += holders;
        if (all) {
            ++forced;
        }
        maxTickNs = Math.max(maxTickNs, spentNs);
    }

    /** Records the player saves of this server tick. */
    public static void spentPlayers(final long tick, final long ns, final int count) {
        spent(tick, ns, 0, false);
        players += count;
    }

    public static String status() {
        return "requests=" + requests + " queued=" + queued + " drained=" + drained + " forced=" + forced
            + " maxTickUs=" + maxTickNs / 1000L + " budgetUs=" + BUDGET_NS / 1000L + " maxTicks=" + MAX_TICKS
            + " players=" + players;
    }

    public static final class Scope implements AutoCloseable {
        /** Depth to restore for a pause, or -1 for an opened save. */
        private final int restore;
        private boolean closed;

        private Scope(final int restore) {
            this.restore = restore;
        }

        @Override
        public void close() {
            if (!this.closed) {
                this.closed = true;
                if (this.restore < 0) {
                    --depth;
                } else {
                    depth = this.restore;
                }
            }
        }
    }
}
