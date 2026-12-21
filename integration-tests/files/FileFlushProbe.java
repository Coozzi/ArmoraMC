package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/** One warm run on a newly generated, disposable flat test world. */
public final class FileFlushProbe extends JavaPlugin implements Listener {
    private final long[][] samples = new long[25][];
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
        used = true;
        var block = player.getLocation().getChunk().getBlock(3, 101, 4);
        new BukkitRunnable() {
            int i;
            @Override public void run() {
                if (!player.isOnline()) throw new IllegalStateException("Client left");
                if (i == samples.length) {
                    measuring = false;
                    cancel();
                    if (count != ticks.length) throw new IllegalStateException("Wrong tick window");
                    getLogger().info("FILE_SAMPLES " + Arrays.deepToString(samples));
                    getLogger().info("FILE_TICKS " + Arrays.toString(ticks));
                    return;
                }
                measuring = i >= 5;
                player.setLevel(i + 1);
                block.setType((i & 1) == 0 ? Material.STONE : Material.AIR, false);
                long start = System.nanoTime();
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush"))
                    throw new IllegalStateException("Save failed");
                long command = System.nanoTime() - start;
                long[] files = org.mcserver.acceleration.FileFlush.lastSample();
                long[] worlds = org.mcserver.acceleration.WorldFlush.lastSample();
                samples[i++] = new long[] {command, files[0], worlds[4], files[3], worlds[6], files[5], files[7]};
            }
        }.runTaskTimer(this, 60, 10);
        return true;
    }
}
