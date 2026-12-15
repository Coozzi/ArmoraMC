package org.mcserver.acceleration;

import java.util.ArrayList;
import java.util.function.LongSupplier;

/** Shared by all worlds on the server thread. No chunk references survive a tick. */
public final class TickAutosave {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.tickBudgetAutosave");
    private static final long SLICE = 5_000_000L;
    private static final long RESERVE = 5_000_000L;
    private static final int MAX_DELAY = 20;

    @FunctionalInterface
    public interface World {
        void saveDue(TickAutosave budget);
    }

    private final LongSupplier clock;
    private final ArrayList<World> worlds = new ArrayList<>();
    private boolean collecting;
    private int first;
    private long end, started, estimate = 50_000L;
    private long windows, deferred, catchup, scans, saves, overruns, peakDelay, workNs;

    public TickAutosave(LongSupplier clock) {
        this.clock = clock;
    }

    public void begin() {
        collecting = true;
    }

    /** Calls outside normal world processing retain the original immediate behavior. */
    public boolean enqueue(World world) {
        if (!collecting) return false;
        if (!worlds.contains(world)) worlds.add(world);
        return true;
    }

    public void clear() {
        collecting = false;
        worlds.clear();
    }

    public void drain(long deadline, long period) {
        collecting = false;
        int count = worlds.size();
        if (count == 0) return;
        long start = clock.getAsLong();
        long reserve = Math.min(RESERVE, period / 10);
        long slice = Math.min(SLICE, period / 10);
        end = start + Math.min(slice, Math.max(0L, deadline - start - reserve));
        windows++;
        first %= count;
        for (int offset = 0; offset < count; offset++) {
            worlds.get((first + offset) % count).saveDue(this);
        }
        first++;
        long finish = clock.getAsLong();
        workNs += finish - start;
        if (finish - end > 0L && end != start) overruns++;
    }

    /** Check before removing even a clean holder. Never postpone old work indefinitely. */
    public boolean admit(long overdue) {
        peakDelay = Math.max(peakDelay, overdue);
        started = clock.getAsLong();
        if (end - started >= estimate) return true;
        if (overdue >= MAX_DELAY) {
            catchup++;
            return true;
        }
        deferred++;
        return false;
    }

    public void completed(boolean saved) {
        scans++;
        if (!saved) return;
        saves++;
        long elapsed = clock.getAsLong() - started;
        // Smooth snapshot cost. A single long pause must not block future admissions.
        estimate = Math.clamp(estimate + (elapsed - estimate) / 4, 10_000L, 1_000_000L);
    }

    public String status() {
        return "windows=" + windows + " deferred=" + deferred + " catchup=" + catchup
            + " scans=" + scans + " saves=" + saves + " overruns=" + overruns
            + " peakDelay=" + peakDelay + " workNs=" + workNs;
    }
}
