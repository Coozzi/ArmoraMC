package org.mcserver.test;

import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reports what the test mode of {@code SpawnLookups} found, and starts and stops a listener while the server runs.
 *
 * <p>{@code spawnprobe status} prints the counters. {@code spawnprobe cancel} registers a listener that cancels every
 * natural spawn attempt, {@code spawnprobe allow} removes it. Both print how many attempts and spawns there were.
 */
public final class SpawnProbe extends JavaPlugin implements Listener {
    private final Listener canceller = new Listener() {
        @EventHandler public void onAttempt(PreCreatureSpawnEvent event) {
            if (event.getReason() != CreatureSpawnEvent.SpawnReason.NATURAL) return;
            attempts++;
            event.setCancelled(true);
        }
    };
    private long attempts, spawns;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onSpawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL) spawns++;
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || args.length != 1) return false;
        if (args[0].equals("status")) {
            try {
                getLogger().info("SPAWN_STATUS " + Class.forName("org.mcserver.acceleration.SpawnLookups").getMethod("status").invoke(null));
            } catch (ReflectiveOperationException e) {
                getLogger().info("SPAWN_STATUS missing");
            }
            return true;
        }
        getLogger().info("SPAWN_COUNT attempts=" + attempts + " spawns=" + spawns);
        attempts = spawns = 0;
        if (args[0].equals("cancel")) Bukkit.getPluginManager().registerEvents(canceller, this);
        else HandlerList.unregisterAll(canceller);
        return true;
    }
}
