package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Statistic;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/** One warm run on a newly generated, disposable flat test world. */
public final class FileFlushProbe extends JavaPlugin implements Listener {
    private final long[][] samples = new long[25][];
    private final long[][] worldSamples = new long[25][];
    private final long[][] fileDetail = new long[25][];
    private final long[] ticks = new long[200];
    private int count;
    private boolean used, measuring;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void tick(ServerTickEndEvent event) {
        if (measuring) ticks[count++] = Math.round(event.getTickDuration() * 1e6);
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (used || sender != Bukkit.getConsoleSender() || !Boolean.getBoolean("armoramc.trackFileFlush")) return false;
        var player = Bukkit.getPlayerExact("MCTest");
        if (player == null) return false;
        boolean json = args.length == 1 && args[0].equals("json");
        boolean verify = args.length == 1 && args[0].equals("verify");
        var progress = json || verify ? player.getAdvancementProgress(
            java.util.Objects.requireNonNull(Bukkit.getAdvancement(NamespacedKey.minecraft("story/mine_stone")))) : null;
        // Two already loaded chunks next to the player, so forcing them never generates terrain.
        var here = player.getLocation().getChunk();
        var world = player.getWorld();
        int x = here.getX(), z = here.getZ();
        if (verify) {
            if (player.getStatistic(Statistic.JUMP) != 125 || !progress.isDone())
                throw new IllegalStateException("Reloaded JSON markers missing");
            // The first forced chunk was released during the warm-up, the second was forced near the end.
            if (world.isChunkForceLoaded(x - 2, z - 2) || !world.isChunkForceLoaded(x + 2, z + 2))
                throw new IllegalStateException("Reloaded forced chunks wrong");
            getLogger().info("JSON_RELOADED");
            return true;
        }
        if (json && !Boolean.getBoolean("armoramc.trackPlayerJson")) throw new IllegalStateException("Missing JSON counters");
        used = true;
        var block = player.getLocation().getChunk().getBlock(3, 101, 4);
        new BukkitRunnable() {
            int i;
            final long[][] jsonSamples = json ? new long[samples.length][] : null;
            final com.sun.management.OperatingSystemMXBean os = json
                ? ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class) : null;
            long cpu, startNs, heap;
            @Override public void run() {
                if (!player.isOnline()) throw new IllegalStateException("Client left");
                if (i == samples.length) {
                    measuring = false;
                    cancel();
                    if (count != ticks.length) throw new IllegalStateException("Wrong tick window");
                    if (json) {
                        long elapsed = System.nanoTime() - startNs;
                        getLogger().info("JSON_WINDOW " + elapsed + " " + (os.getProcessCpuTime() - cpu) + " " + heap);
                        getLogger().info("JSON_SAMPLES " + Arrays.deepToString(jsonSamples));
                    }
                    if (worldSamples[0] != null) {
                        getLogger().info("WORLD_SAMPLES " + Arrays.deepToString(worldSamples));
                        getLogger().info("WORLD_WRITTEN " + org.mcserver.acceleration.WorldFlush.written());
                        getLogger().info("FILE_DETAIL " + Arrays.deepToString(fileDetail));
                        getLogger().info("WORLD_ENCODED " + org.mcserver.acceleration.WorldFlush.encoded());
                        if (org.mcserver.acceleration.UnsavedTrace.ENABLED)
                            getLogger().info("UNSAVED_SITES " + org.mcserver.acceleration.UnsavedTrace.sites());
                    }
                    getLogger().info("FILE_SAMPLES " + Arrays.deepToString(samples));
                    getLogger().info("FILE_TICKS " + Arrays.toString(ticks));
                    return;
                }
                measuring = i >= 5;
                if (i == 5 && org.mcserver.acceleration.UnsavedTrace.ENABLED) org.mcserver.acceleration.UnsavedTrace.reset();
                if (json) {
                    if (i == 5) {
                        cpu = os.getProcessCpuTime();
                        startNs = System.nanoTime();
                    }
                    if (measuring) heap = Math.max(heap, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                    player.setStatistic(Statistic.JUMP, 101 + i);
                    if ((i == 6 || i == 18) && !progress.awardCriteria("get_stone")) throw new IllegalStateException("Award failed");
                    if (i == 12 && !progress.revokeCriteria("get_stone")) throw new IllegalStateException("Revoke failed");
                }
                // Persistent tickets: the overworld list fills and empties in the warm-up, then fills again.
                if (i == 0) world.setChunkForceLoaded(x - 2, z - 2, true);
                if (i == 2) world.setChunkForceLoaded(x - 2, z - 2, false);
                if (i == 20) world.setChunkForceLoaded(x + 2, z + 2, true);
                player.setLevel(i + 1);
                block.setType((i & 1) == 0 ? Material.STONE : Material.AIR, false);
                long start = System.nanoTime();
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush"))
                    throw new IllegalStateException("Save failed");
                long command = System.nanoTime() - start;
                long[] files = org.mcserver.acceleration.FileFlush.lastSample();
                long[] worlds = org.mcserver.acceleration.WorldFlush.lastSample();
                if (json) jsonSamples[i] = org.mcserver.acceleration.FileFlush.lastJsonSample();
                fileDetail[i] = files;
                long[] outer = org.mcserver.acceleration.WorldFlush.lastOuter();
                if (outer != null && worlds.length > 8) {
                    // Full WorldFlush sample, then saveEverything total and its low disk space check.
                    worldSamples[i] = Arrays.copyOf(worlds, worlds.length + 2);
                    worldSamples[i][worlds.length] = outer[0];
                    worldSamples[i][worlds.length + 1] = outer[1];
                }
                samples[i++] = new long[] {command, files[0], worlds[4], files[3], worlds[6], files[5], files[7]};
                if (i == samples.length && worldSamples[0] != null) {
                    // Game time cannot advance inside this task, so each world's last flush wrote these values.
                    var times = new java.util.TreeMap<String, Long>();
                    for (var world : Bukkit.getWorlds()) times.put(world.getKey().toString(), world.getGameTime());
                    getLogger().info("WORLD_TIMES " + times);
                    getLogger().info("IDLE_TICKETS " + org.mcserver.acceleration.IdleTickets.skipped());
                }
            }
        }.runTaskTimer(this, 60, 10);
        return true;
    }
}
