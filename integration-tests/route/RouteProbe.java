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
    private final com.sun.management.OperatingSystemMXBean os =
        (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private int count, visited, flushTick = -1;
    private long start, cpu, heap, save;
    private boolean active, used;

    @Override public void onEnable() {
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
                        var chunk = pos.getChunk();
                        for (int x = 0; x < 16; ++x) {
                            chunk.getBlock(x, 3, 2).setType(Material.STONE, false);
                            if ((x & 1) == 0) chunk.getBlock(x, 3, 2).setType(Material.AIR, false);
                        }
                        getLogger().info("ROUTE_VISIT " + ++visited);
                    } else if (flushTick < 0) {
                        flushTick = count;
                        long begin = System.nanoTime();
                        if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush"))
                            throw new IllegalStateException("Route save failed");
                        save = System.nanoTime() - begin;
                    } else if (count == flushTick + 121) {
                        active = false;
                        cancel();
                        long elapsed = System.nanoTime() - start;
                        long usedCpu = os.getProcessCpuTime() - cpu;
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
