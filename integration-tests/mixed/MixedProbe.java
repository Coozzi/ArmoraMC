package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/** Disposable flat worlds only. Identical Bukkit workload for Purpur and both fork modes. */
public final class MixedProbe extends JavaPlugin implements Listener {
    private static final int SAVES = 240;
    private static final int READS = 2 * SAVES;
    private final long[] ticks = new long[10 * SAVES];
    private final long[] loads = new long[READS];
    private final long[] starts = new long[SAVES];
    private final long[] saves = new long[SAVES];
    private final OperatingSystemMXBean os =
            (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private boolean busy, measuring, saving;
    private int tick, order, completed, outstanding, peak;
    private long cpu, begin, heap, lastCallback;
    private NamespacedKey marker;

    @Override public void onEnable() {
        marker = new NamespacedKey(this, "mixed");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void tickEnd(ServerTickEndEvent event) {
        if (measuring) ticks[tick - 1] = Math.round(event.getTickDuration() * 1e6);
    }

    @EventHandler public void save(WorldSaveEvent event) {
        if (!saving) return;
        World w = event.getWorld();
        order = order * 10 + switch (w.getEnvironment()) {
            case NORMAL -> 1;
            case NETHER -> 2;
            case THE_END -> 3;
            default -> 9;
        };
        w.getPersistentDataContainer().set(marker, PersistentDataType.INTEGER, tick);
    }

    // A permutation of 24 x 20 chunks. The second read of each pair races a save.
    private static int index(int i) { return (137 * i + 29) % READS; }
    private static int x(int i) { return 1920 + index(i) % 24; }
    private static int z(int i) { return 1920 + index(i) / 24; }
    private static Material expected(int i) { return i % 3 == 0 ? Material.BRICKS : Material.GRANITE; }

    private void load(World world, int i) {
        if (world.isChunkLoaded(x(i), z(i))) throw new IllegalStateException("hot read " + i);
        peak = Math.max(peak, ++outstanding);
        long start = System.nanoTime();
        world.getChunkAtAsync(x(i), z(i), false).whenComplete((chunk, failure) -> {
            long now = System.nanoTime();
            if (failure != null || chunk == null || !Bukkit.isPrimaryThread()
                    || chunk.getX() != x(i) || chunk.getZ() != z(i)
                    || chunk.getBlock(0, 80, 0).getType() != expected(i)) {
                getLogger().severe("Invalid mixed read " + i);
                return;
            }
            loads[i] = now - start;
            lastCallback = now;
            outstanding--;
            completed++;
        });
    }

    private void edits(World world, int cycle, boolean verify) {
        for (int i = 0; i < 16; i++) {
            var block = world.getBlockAt((1600 + i % 4) * 16 + cycle % 16,
                    80 + cycle / 16, (1600 + i / 4) * 16);
            Material value = expected(cycle + i);
            if (verify) {
                if (block.getType() != value) throw new IllegalStateException("Missing mixed edit");
            } else {
                block.setType(value, false);
            }
        }
    }

    private void step(World world) {
        int cycle = tick / 10;
        if (tick % 10 == 0) edits(world, cycle, false);
        if (tick % 5 == 4) load(world, tick / 5);
        if (tick % 10 == 9) {
            saving = true;
            order = 0;
            long start = starts[cycle] = System.nanoTime();
            boolean ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush");
            saves[cycle] = System.nanoTime() - start;
            saving = false;
            if (!ok || order != 123) throw new IllegalStateException("Save failed or event order changed");
            heap = Math.max(heap, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        }
        tick++;
    }

    private void finish(long end) {
        long elapsed = System.nanoTime() - begin;
        long used = os.getProcessCpuTime() - cpu;
        for (int i = 0; i < SAVES; i++) {
            getLogger().info("MIX_ROW " + i + " " + starts[i] + " " + saves[i] + " "
                    + loads[2*i] + " " + loads[2*i+1] + " " + Arrays.toString(Arrays.copyOfRange(ticks, i*10, i*10+10)));
        }
        getLogger().info("MIX_DONE " + elapsed + " " + used + " " + heap + " " + peak
                + " " + Math.max(0, lastCallback - end) + " " + (end - begin));
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || busy || args.length != 1) return false;
        busy = true;
        World world = Bukkit.getWorlds().getFirst();
        new BukkitRunnable() {
            int warmup;
            long end;
            @Override public void run() {
                switch (args[0]) {
                    case "prepare" -> {
                        if (warmup < READS) {
                            int i = warmup++;
                            world.getBlockAt(x(i) * 16, 80, z(i) * 16).setType(expected(i), false);
                            return;
                        }
                        for (int i = 0; i < 16; i++) world.getChunkAt(1600 + i % 4, 1600 + i / 4);
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush");
                        getLogger().info("MIX_PREPARED");
                    }
                    case "verify" -> {
                        if (Bukkit.getWorlds().size() != 3 || !Bukkit.getWorlds().stream().allMatch(w ->
                                Integer.valueOf(ticks.length - 1).equals(w.getPersistentDataContainer()
                                        .get(marker, PersistentDataType.INTEGER)))) throw new IllegalStateException("Missing marker");
                        for (int i = 0; i < SAVES; i++) edits(world, i, true);
                        getLogger().info("MIX_VERIFIED");
                    }
                    case "measure" -> {
                        if (warmup == 0) {
                            for (int i = 0; i < 16; i++) world.addPluginChunkTicket(1600 + i % 4, 1600 + i / 4, MixedProbe.this);
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush");
                            getLogger().info("MIX_READY");
                        }
                        if (warmup++ < 60) return;
                        if (tick == 0) {
                            measuring = true;
                            cpu = os.getProcessCpuTime();
                            begin = System.nanoTime();
                        }
                        if (tick < ticks.length) {
                            step(world);
                            return;
                        }
                        measuring = false;
                        if (end == 0) end = System.nanoTime();
                        if (completed != READS) {
                            if (System.nanoTime() - end > 10_000_000_000L) throw new IllegalStateException("Read timeout");
                            return;
                        }
                        finish(end);
                    }
                    default -> throw new IllegalArgumentException();
                }
                cancel();
            }
        }.runTaskTimer(this, 1L, 1L);
        return true;
    }
}
