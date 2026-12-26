package org.mcserver.test;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.PlatformHooks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;
import org.spigotmc.WatchdogThread;

/**
 * Generates a square of chunks in four passes, one chunk at a time and row by row. Two servers then take the same steps in the
 * same order, no matter how fast they are. The server does not tick until the square is ready.
 */
public final class GenerationProbe extends JavaPlugin {
    private static final ChunkStatus[] PASSES = {ChunkStatus.TERRAIN, ChunkStatus.FEATURES, ChunkStatus.INITIALIZE_LIGHT, ChunkStatus.FULL};
    private static final int[] MARGINS = {2, 1, 1, 0}; // chunks around the square that a pass needs from the pass before it

    @Override
    public void onEnable() {
        Bukkit.getServer().getServerTickManager().setFrozen(true);
    }

    @Override
    public boolean onCommand(final CommandSender sender, final Command command, final String label, final String[] args) {
        final World world = Bukkit.getWorlds().get(Integer.parseInt(args[0]));
        final int side = Integer.parseInt(args[3]);
        final int x0 = Integer.parseInt(args[1]) - side / 2;
        final int z0 = Integer.parseInt(args[2]) - side / 2;
        final long start = System.nanoTime();
        for (int pass = 0; pass < PASSES.length; pass++) {
            final int margin = MARGINS[pass];
            for (int z = z0 - margin; z < z0 + side + margin; z++) {
                for (int x = x0 - margin; x < x0 + side + margin; x++) {
                    if (!generate(((CraftWorld) world).getHandle(), x, z, PASSES[pass])) {
                        this.getLogger().severe("GENERATION_FAILED " + world.getEnvironment() + " x=" + x + " z=" + z + " status=" + PASSES[pass]);
                        return true;
                    }
                    WatchdogThread.tick(); // this tick may take longer than the ten seconds after which the server warns
                }
            }
        }
        this.getLogger().info("GENERATED " + world.getEnvironment() + " chunks=" + side * side + " ms=" + (System.nanoTime() - start) / 1_000_000);
        return true;
    }

    private static boolean generate(final ServerLevel level, final int x, final int z, final ChunkStatus status) {
        final Boolean[] done = {null};
        PlatformHooks.get().scheduleChunkLoad(level, x, z, true, status, true, Priority.NORMAL, chunk -> done[0] = chunk != null);
        level.getChunkSource().mainThreadProcessor.managedBlock(() -> done[0] != null);
        return done[0];
    }
}
