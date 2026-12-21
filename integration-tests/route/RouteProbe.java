package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/** Console-only workload for a fresh, whitelisted loopback world. */
public final class RouteProbe extends JavaPlugin implements Listener {
    private final long[] ticks = new long[2400];
    private final long[][] edits = new long[8][4];
    private String queueBefore, queueAfter;
    private long[] worlds;
    private long[] files;
    private long[] work;
    private com.sun.management.ThreadMXBean allocations;
    private long totalBytes, serverBytes;

    private static String queueStatus() {
        String queue = org.mcserver.monitoring.SaveQueue.status();
        try {
            queue += org.mcserver.monitoring.SaveQueue.snapshotStatus();
            return queue + org.mcserver.acceleration.FlushAssist.status();
        } catch (NoSuchMethodError | NoClassDefFoundError olderControl) {
            return queue;
        }
    }

    private static long[] workCounters() {
        return new long[] {
            org.mcserver.monitoring.SaveQueue.serializationNanos(),
            org.mcserver.acceleration.FlushPriority.counters()[1],
            org.mcserver.acceleration.SectionPalettes.sharedHits()
        };
    }
    private long reused = -1;
    private final com.sun.management.OperatingSystemMXBean os =
        (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private int count, visited, flushTick = -1;
    private long start, cpu, heap, save;
    private boolean active, used;

    @Override public void onEnable() {
        if (Boolean.getBoolean("armoramc.trackFlushAllocations")) {
            allocations = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
            if (allocations == null || !allocations.isThreadAllocatedMemoryEnabled()
                    || allocations.getTotalThreadAllocatedBytes() < 0 || allocations.getCurrentThreadAllocatedBytes() < 0)
                throw new IllegalStateException("Flush allocation counters unavailable");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void tick(ServerTickEndEvent event) {
        if (active && count < ticks.length) ticks[count++] = Math.round(event.getTickDuration() * 1e6);
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (used || sender != Bukkit.getConsoleSender()) return false;
        Player player = Bukkit.getPlayerExact("MCTest");
        if (player == null) return false;
        used = true;
        player.setGameMode(GameMode.SPECTATOR);
        player.teleportAsync(new Location(player.getWorld(), 512.5, 10, 512.5)).thenAccept(ok -> {
            if (!ok) throw new IllegalStateException("Route teleport failed");
            new BukkitRunnable() {
                @Override public void run() {
                    if (!player.isOnline() || count >= ticks.length) {
                        cancel();
                        getLogger().warning("ROUTE_ABORT");
                        return;
                    }
                    if (!active) {
                        start = System.nanoTime();
                        cpu = os.getProcessCpuTime();
                        active = true;
                        getLogger().info("ROUTE_READY");
                    }
                    heap = Math.max(heap, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                    if (visited < 8) {
                        Location pos = player.getLocation();
                        if (pos.getBlockX() != 528 + visited * 16 || pos.getBlockZ() != 512) return;
                        long[] edit = edits[visited];
                        edit[0] = count;
                        long begin = System.nanoTime();
                        var chunk = pos.getChunk();
                        long acquired = System.nanoTime();
                        edit[1] = acquired - begin;
                        for (int x = 0; x < 16; ++x) {
                            chunk.getBlock(x, 3, 2).setType(Material.STONE, false);
                            if (x == 0) edit[2] = System.nanoTime() - acquired;
                            if ((x & 1) == 0) chunk.getBlock(x, 3, 2).setType(Material.AIR, false);
                        }
                        edit[3] = System.nanoTime() - acquired - edit[2];
                        getLogger().info("ROUTE_VISIT " + ++visited);
                    } else if (flushTick < 0) {
                        flushTick = count;
                        if (Boolean.getBoolean("armoramc.trackSaveQueue")) {
                            queueBefore = queueStatus();
                        }
                        if (Boolean.getBoolean("armoramc.trackSectionNbt")) {
                            reused = org.mcserver.acceleration.SectionPalettes.counters()[1];
                        }
                        if (Boolean.getBoolean("armoramc.trackFlushWork")) work = workCounters();
                        if (allocations != null) {
                            totalBytes = allocations.getTotalThreadAllocatedBytes();
                            serverBytes = allocations.getCurrentThreadAllocatedBytes();
                        }
                        long begin = System.nanoTime();
                        if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush"))
                            throw new IllegalStateException("Route save failed");
                        save = System.nanoTime() - begin;
                        if (allocations != null) {
                            serverBytes = allocations.getCurrentThreadAllocatedBytes() - serverBytes;
                            totalBytes = allocations.getTotalThreadAllocatedBytes() - totalBytes;
                        }
                        if (Boolean.getBoolean("armoramc.trackFileFlush")) {
                            files = org.mcserver.acceleration.FileFlush.lastSample();
                            if (files == null) throw new IllegalStateException("Missing file timings");
                        }
                        if (work != null) {
                            long[] after = workCounters();
                            for (int i = 0; i < work.length; ++i) work[i] = after[i] - work[i];
                        }
                        if (reused >= 0) reused = org.mcserver.acceleration.SectionPalettes.counters()[1] - reused;
                        if (queueBefore != null) {
                            queueAfter = queueStatus();
                        }
                        if (Boolean.getBoolean("armoramc.trackWorldFlush")) {
                            worlds = org.mcserver.acceleration.WorldFlush.lastSample();
                        }
                    } else if (count == flushTick + 121) {
                        active = false;
                        cancel();
                        long elapsed = System.nanoTime() - start;
                        long usedCpu = os.getProcessCpuTime() - cpu;
                        getLogger().info("ROUTE_EDITS " + Arrays.deepToString(edits));
                        if (worlds != null) getLogger().info("ROUTE_WORLDS " + Arrays.toString(worlds));
                        if (files != null) getLogger().info("ROUTE_FILES " + Arrays.toString(files));
                        if (work != null) getLogger().info("ROUTE_WORK " + Arrays.toString(work));
                        if (allocations != null) getLogger().info("ROUTE_ALLOC " + totalBytes + " " + serverBytes);
                        if (reused >= 0) getLogger().info("ROUTE_REUSED " + reused);
                        if (queueBefore != null) {
                            getLogger().info("ROUTE_QUEUE " + queueBefore);
                            getLogger().info("ROUTE_QUEUE " + queueAfter);
                        }
                        for (int i = 0; i < count; i += 80)
                            getLogger().info("ROUTE_TICKS " + Arrays.toString(Arrays.copyOfRange(ticks, i, Math.min(count, i + 80))));
                        getLogger().info("ROUTE_DONE " + flushTick + " " + save + " " + elapsed + " " + usedCpu + " " + heap);
                    }
                }
            }.runTaskTimer(this, 40, 1);
        });
        return true;
    }
}
