package org.mcserver.test;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@code pauseprobe [SECONDS]} prints whether the server says that it is paused, how far the game time is and how often a task of this plugin ran.
 * With a number it first sets the time after which an empty server pauses, as {@code pause-when-empty-seconds} does.
 */
public final class PauseProbe extends JavaPlugin {
    private int ran;

    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskTimer(this, () -> ran++, 1, 1);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0) Bukkit.setPauseWhenEmptyTime(Integer.parseInt(args[0]));
        getLogger().info("PAUSE_STATE paused=" + (Bukkit.getServer().isPaused() ? 1 : 0) + " time=" + Bukkit.getWorlds().getFirst().getGameTime() + " ran=" + ran);
        return true;
    }
}
