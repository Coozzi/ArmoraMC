package org.mcserver.acceleration;

import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;

/** Per-world, tick-thread only. The configured Paper cap always wins. */
public final class AdaptiveAutosave {
    private static final int MAX_DELAY_TICKS = 20;
    private static final int RECOVERY_TICKS = 5;
    private final OperatingSystemMXBean os =
        ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean bean ? bean : null;
    private long sampleTick = -1, sampleWall, sampleCpu;
    private double cpu = -1;
    private int cap;
    private long lastChange = -1, lastDecision = -1;
    private long decisions, limited, catchup, tickBusy, ioBusy, cpuBusy, peakTasks, peakDelay;

    public int budget(long tick, int maximum, long overdue, long averageNanos, long targetNanos, long tasks) {
        if (os != null && (sampleTick < 0 || tick - sampleTick >= 20)) {
            long now = System.nanoTime();
            long used = os.getProcessCpuTime();
            cpu = sampleTick < 0 ? -1 : utilization(used, sampleCpu, now - sampleWall,
                Runtime.getRuntime().availableProcessors());
            sampleTick = tick;
            sampleWall = now;
            sampleCpu = used;
        }
        return decide(tick, maximum, overdue, averageNanos, targetNanos, tasks, cpu);
    }

    static double utilization(long used, long previous, long elapsed, int processors) {
        if (previous < 0 || used < previous || elapsed <= 0 || processors <= 0) return -1;
        return Math.min(1.0, (used - previous) / (double) elapsed / processors);
    }

    int decide(long tick, int maximum, long overdue, long averageNanos, long targetNanos, long tasks, double load) {
        if (maximum <= 1 || overdue < 0) return maximum;
        if (lastDecision == tick) return Math.min(cap, maximum);
        if (lastDecision < 0 || tick - lastDecision >= MAX_DELAY_TICKS) cap = maximum;
        lastDecision = tick;
        cap = Math.min(cap, maximum);
        decisions++;
        peakDelay = Math.max(peakDelay, overdue);
        peakTasks = Math.max(peakTasks, tasks);
        boolean slow = targetNanos > 0 && averageNanos >= targetNanos * 0.8;
        boolean busy = tasks >= Math.clamp(maximum, 4, 32);
        boolean loaded = load >= 0.8;
        if (slow) tickBusy++;
        if (busy) ioBusy++;
        if (loaded) cpuBusy++;
        if (overdue >= MAX_DELAY_TICKS) {
            // Stop adding delay. This cannot guarantee a deadline if the disk is saturated.
            catchup++;
            cap = maximum;
            lastChange = tick;
        } else if (slow || busy || loaded) {
            cap = Math.max(1, cap / 2);
            lastChange = tick;
        } else if (cap < maximum && tick - lastChange >= RECOVERY_TICKS) {
            cap++;
            lastChange = tick;
        }
        if (cap < maximum) limited++;
        return cap;
    }

    public String status() {
        return "decisions=" + decisions + " limited=" + limited + " catchup=" + catchup
            + " tickBusy=" + tickBusy + " ioBusy=" + ioBusy + " cpuBusy=" + cpuBusy
            + " peakTasks=" + peakTasks + " peakDelay=" + peakDelay + " cap=" + cap;
    }
}
