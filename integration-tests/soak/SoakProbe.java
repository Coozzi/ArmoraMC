package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/**
 * Console-only release soak workload for a disposable, whitelisted loopback world.
 *
 * <p>{@code mcsoak start SECONDS} edits blocks and keeps named armor stands near the moving test player,
 * runs periodic saves on top of the normal autosave and logs per-minute tick and memory statistics. At the
 * end it writes a ledger of the expected final world state. After a restart, {@code mcsoak verify} loads the
 * recorded chunks and compares them with the ledger.
 */
public final class SoakProbe extends JavaPlugin implements Listener {
    private static final int EDIT_Y = 200;
    private static final int VERIFY_PER_TICK = 10;
    private static final Material[] CYCLE = {Material.STONE, Material.GLASS, Material.OAK_PLANKS, Material.AIR};
    private final List<Long> minute = new ArrayList<>();
    private final List<Long> all = new ArrayList<>();
    private final Map<String, Material> blocks = new LinkedHashMap<>();
    private final ArrayDeque<String> stands = new ArrayDeque<>();
    private final Map<String, long[]> standChunks = new LinkedHashMap<>();
    private boolean active, used;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private long gcMillis = gcMillis();
    private int tickNumber;

    private static long gcMillis() {
        long total = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) total += Math.max(0, gc.getCollectionTime());
        return total;
    }

    private static final int SAVE_WINDOW = 200;
    private int saveWindow, saveOver50;
    private long saveMax, saveSum, threadCpu;

    @EventHandler public void tick(ServerTickEndEvent event) {
        long gc = gcMillis();
        // Server thread CPU since the previous tick ended. Far less than the tick's length means it waited.
        long cpu = ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
        if (active) {
            long ns = Math.round(event.getTickDuration() * 1e6);
            minute.add(ns);
            tickNumber++;
            // Attribute long ticks: collector time that elapsed since the previous tick ended.
            if (ns > 50_000_000L) getLogger().info("SOAK_STALL {\"tick\":" + tickNumber + ",\"ns\":" + ns
                + ",\"gcMs\":" + (gc - gcMillis) + ",\"cpuNs\":" + (cpu - threadCpu) + "}");
            if (saveWindow > 0) {
                // The tick that ran save-all and the following ones, which carry any spread snapshots.
                saveMax = Math.max(saveMax, ns);
                saveSum += ns;
                if (ns > 50_000_000L) saveOver50++;
                if (--saveWindow == 0) getLogger().info("SOAK_SAVEALL {\"tick\":" + tickNumber + ",\"window\":"
                    + SAVE_WINDOW + ",\"max\":" + saveMax + ",\"sum\":" + saveSum + ",\"over50\":" + saveOver50 + "}");
            }
        }
        gcMillis = gc;
        threadCpu = cpu;
    }

    private Path ledger() {
        return getDataFolder().toPath().resolve("soak-ledger.txt");
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || args.length == 0) return false;
        if (args[0].equals("verify")) {
            verify();
            return true;
        }
        if (!args[0].equals("start") || args.length != 2 || used) return false;
        Player player = Bukkit.getPlayerExact("MCTest");
        if (player == null) return false;
        used = true;
        int seconds = Integer.parseInt(args[1]);
        player.setGameMode(GameMode.SPECTATOR);
        player.teleportAsync(new Location(player.getWorld(), 0.5, 120, 0.5)).thenAccept(ok -> {
            if (!ok) throw new IllegalStateException("Soak teleport failed");
            getLogger().info("SOAK_READY");
            active = true;
            run(player, seconds * 20);
        });
        return true;
    }

    private void run(Player player, int length) {
        var memory = ManagementFactory.getMemoryMXBean();
        new BukkitRunnable() {
            int tick, edits, spawned;

            @Override public void run() {
                if (!player.isOnline()) {
                    cancel();
                    throw new IllegalStateException("Soak client left early");
                }
                tick++;
                World world = player.getWorld();
                Location at = player.getLocation();
                if (tick % 40 == 0) {
                    // Rewrite one of nine positions around the player; the ledger keeps the last write.
                    int x = at.getBlockX() + (edits % 3 - 1) * 5, z = at.getBlockZ() + (edits / 3 % 3 - 1) * 5;
                    Material type = CYCLE[edits % CYCLE.length];
                    world.getBlockAt(x, EDIT_Y, z).setType(type, false);
                    blocks.put(world.getKey() + " " + x + " " + EDIT_Y + " " + z, type);
                    edits++;
                }
                if (tick % 600 == 0) {
                    String name = "soak-" + spawned++;
                    Location where = new Location(world, at.getBlockX() + 0.5, EDIT_Y + 1, at.getBlockZ() + 0.5);
                    world.spawn(where, ArmorStand.class, stand -> {
                        stand.customName(net.kyori.adventure.text.Component.text(name));
                        stand.setGravity(false);
                        stand.setPersistent(true);
                    });
                    stands.addLast(name);
                    standChunks.put(name, new long[] {where.getBlockX() >> 4, where.getBlockZ() >> 4});
                    if (spawned % 3 == 0) {
                        // Remove the oldest stand that is still loaded, so the ledger also covers removals.
                        String oldest = stands.peekFirst();
                        for (Entity entity : world.getEntitiesByClass(ArmorStand.class)) {
                            if (oldest.equals(plain(entity))) {
                                entity.remove();
                                stands.removeFirst();
                                standChunks.remove(oldest);
                                break;
                            }
                        }
                    }
                }
                if (tick % 3600 == 0) {
                    saveWindow = SAVE_WINDOW;
                    saveMax = saveSum = 0L;
                    saveOver50 = 0;
                    if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all"))
                        throw new IllegalStateException("Periodic save failed");
                }
                if (tick % 1200 == 0 || tick == length) {
                    long[] sorted = minute.stream().mapToLong(Long::longValue).sorted().toArray();
                    all.addAll(minute);
                    minute.clear();
                    int chunks = 0, entities = 0;
                    for (World w : Bukkit.getWorlds()) {
                        chunks += w.getLoadedChunks().length;
                        entities += w.getEntityCount();
                    }
                    getLogger().info("SOAK_MINUTE {\"tick\":" + tick + ",\"ticks\":" + sorted.length
                        + ",\"p50\":" + pct(sorted, 50) + ",\"p99\":" + pct(sorted, 99)
                        + ",\"max\":" + (sorted.length == 0 ? 0 : sorted[sorted.length - 1])
                        + ",\"over50\":" + Arrays.stream(sorted).filter(t -> t > 50_000_000L).count()
                        + ",\"heapUsed\":" + memory.getHeapMemoryUsage().getUsed()
                        + ",\"chunks\":" + chunks + ",\"entities\":" + entities
                        + ",\"x\":" + at.getBlockX() + ",\"z\":" + at.getBlockZ() + "}");
                }
                if (tick == length) {
                    active = false;
                    cancel();
                    writeLedger();
                    logSwitchStatus();
                    long[] sorted = all.stream().mapToLong(Long::longValue).sorted().toArray();
                    getLogger().info("SOAK_DONE {\"ticks\":" + sorted.length + ",\"p50\":" + pct(sorted, 50)
                        + ",\"p99\":" + pct(sorted, 99) + ",\"max\":" + sorted[sorted.length - 1]
                        + ",\"over50\":" + Arrays.stream(sorted).filter(t -> t > 50_000_000L).count()
                        + ",\"edits\":" + edits + ",\"blocks\":" + blocks.size() + ",\"stands\":" + stands.size() + "}");
                }
            }
        }.runTaskTimer(this, 1, 1);
    }

    /** Logs the counters of opt-in server switches this soak can exercise, when the server has them. */
    private void logSwitchStatus() {
        try {
            Object status = Class.forName("org.mcserver.acceleration.SpreadSaveAll").getMethod("status").invoke(null);
            getLogger().info("SOAK_SPREAD " + status);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Not an ArmoraMC server, or one without the switch.
        }
    }

    private static long pct(long[] sorted, int p) {
        return sorted.length == 0 ? 0 : sorted[Math.min(sorted.length - 1, (int) Math.ceil(sorted.length * p / 100.0) - 1)];
    }

    private static String plain(Entity entity) {
        var name = entity.customName();
        return name == null ? null : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(name);
    }

    private void writeLedger() {
        var out = new StringBuilder();
        blocks.forEach((pos, type) -> out.append("block ").append(pos).append(' ').append(type.name()).append('\n'));
        standChunks.forEach((name, chunk) -> out.append("stand ").append(name).append(' ')
            .append(chunk[0]).append(' ').append(chunk[1]).append('\n'));
        try {
            Files.createDirectories(ledger().getParent());
            Files.writeString(ledger(), out, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write soak ledger", e);
        }
    }

    private void verify() {
        List<String> lines;
        try {
            lines = Files.readAllLines(ledger(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Missing soak ledger", e);
        }
        World world = Bukkit.getWorlds().get(0);
        List<String[]> blockLines = new ArrayList<>();
        Set<String> expected = new HashSet<>();
        Set<Long> chunks = new HashSet<>();
        for (String line : lines) {
            String[] f = line.split(" ");
            if (f[0].equals("block")) {
                blockLines.add(f);
            } else {
                expected.add(f[1]);
                chunks.add(Chunk.getChunkKey(Integer.parseInt(f[2]), Integer.parseInt(f[3])));
            }
        }
        // Each position loads its chunk on the server thread. A few per tick keep a slow host clear of the watchdog,
        // which still reports a load that never finishes.
        new BukkitRunnable() {
            int next;

            @Override public void run() {
                for (int end = Math.min(next + VERIFY_PER_TICK, blockLines.size()); next < end; next++) {
                    String[] f = blockLines.get(next);
                    World w = Bukkit.getWorld(org.bukkit.NamespacedKey.fromString(f[1]));
                    Material found = w.getBlockAt(Integer.parseInt(f[2]), Integer.parseInt(f[3]), Integer.parseInt(f[4])).getType();
                    if (found != Material.valueOf(f[5])) {
                        cancel();
                        getLogger().severe("Block mismatch at " + String.join(" ", f) + ": " + found);
                        return;
                    }
                }
                if (next < blockLines.size()) return;
                cancel();
                verifyStands(world, chunks, expected, next);
            }
        }.runTaskTimer(this, 1, 1);
    }

    private void verifyStands(World world, Set<Long> chunks, Set<String> expected, int blocksChecked) {
        for (long key : chunks) world.addPluginChunkTicket((int) key, (int) (key >> 32), this);
        new BukkitRunnable() {
            int waited;

            @Override public void run() {
                boolean loaded = chunks.stream().mapToLong(Long::longValue).allMatch(key ->
                    world.isChunkLoaded((int) key, (int) (key >> 32))
                        && world.getChunkAt((int) key, (int) (key >> 32)).isEntitiesLoaded());
                if (!loaded && ++waited < 60) return;
                cancel();
                Set<String> found = new HashSet<>();
                for (ArmorStand stand : world.getEntitiesByClass(ArmorStand.class)) {
                    String name = plain(stand);
                    if (name != null && name.startsWith("soak-") && !found.add(name))
                        throw new IllegalStateException("Duplicated armor stand " + name);
                }
                if (!found.equals(expected))
                    throw new IllegalStateException("Armor stands differ: expected " + expected + " found " + found);
                world.removePluginChunkTickets(SoakProbe.this);
                getLogger().info("SOAK_VERIFIED blocks=" + blocksChecked + " stands=" + found.size());
            }
        }.runTaskTimer(this, 1, 10);
    }
}
