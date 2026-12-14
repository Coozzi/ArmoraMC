package org.mcserver.test;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import java.util.Arrays;
import com.destroystokyo.paper.event.server.ServerTickEndEvent;

public final class Probe extends JavaPlugin implements Listener {
    private int hits;
    private final long[] sample = new long[120];
    private int sampleIndex = sample.length;
    @EventHandler public void tick(ServerTickEndEvent event) {
        if (sampleIndex < sample.length) sample[sampleIndex++] = Math.round(event.getTickDuration() * 1e6);
    }
    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void cancel(PlayerCommandPreprocessEvent e) {
        if (e.getMessage().equals("/mcprobe cancel")) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void observe(PlayerCommandPreprocessEvent e) {
        if (e.getMessage().equals("/mcprobe cancel") && e.isCancelled()) getLogger().info("PROBE cancelled");
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender instanceof Player p) {
            boolean allowed = p.hasPermission("mcserver.test.use");
            if (allowed) hits++;
            getLogger().info("PROBE allowed=" + allowed + " op=" + p.isOp() + " hits=" + hits);
        } else if (sender == Bukkit.getConsoleSender()) {
            var world = Bukkit.getWorlds().getFirst();
            var marker = world.getBlockAt(2, 100, 2);
            if (args.length == 1 && args[0].equals("replay")) {
                new BukkitRunnable() {
                    int step;
                    long saveNs;
                    @Override public void run() {
                        if (step == 0) sampleIndex = 0;
                        if (step == 120) {
                            if (sampleIndex != sample.length) throw new IllegalStateException("Incomplete tick sample");
                            Arrays.sort(sample);
                            getLogger().info("REPLAY saveNs=" + saveNs + " tickP99Ns=" + sample[118]);
                            cancel();
                            return;
                        }
                        // One save every ten ticks. Vary the layer so every save repacks new sections.
                        if (step % 10 == 0) {
                            int y = 112 + 16 * (step / 10);
                            for (int x = 0; x < 256; x += 16) {
                                world.getBlockAt(x, y, 0).setType(Material.GOLD_BLOCK, false);
                                world.getBlockAt(x, y, 0).setType(Material.AIR, false);
                                world.getBlockAt(x, y, 1).setType(Material.STONE, false);
                            }
                            long start = System.nanoTime();
                            if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush"))
                                throw new IllegalStateException("save-all failed");
                            saveNs += System.nanoTime() - start;
                        }
                        step++;
                    }
                }.runTaskTimer(this, 100, 1);
                return true;
            }
            if (args.length > 0 && args[0].equals("write")) {
                // Leave an unused palette entry to exercise the real repack path.
                for (int x = 0; x < 128; x += 16) {
                    world.getBlockAt(x, 100, 0).setType(Material.GOLD_BLOCK, false);
                    world.getBlockAt(x, 100, 0).setType(Material.AIR, false);
                    world.getBlockAt(x, 100, 1).setType(Material.STONE, false);
                }
                marker.setType(Material.EMERALD_BLOCK, false);
                world.save();
            }
            getLogger().info("PROBE marker=" + marker.getType() + " hits=" + hits);
        }
        return true;
    }
}
