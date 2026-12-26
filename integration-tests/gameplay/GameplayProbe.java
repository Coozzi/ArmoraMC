package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.data.type.Hopper;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Mixed gameplay load for a disposable, whitelisted loopback world.
 *
 * <p>{@code mcplay setup RESIDENTS EXPLORERS} builds a base with walking lanes between animal pens, villagers,
 * hopper rings, redstone lines and loose items. Residents walk the lanes in survival mode. Explorers fly away
 * from the base in creative mode, so terrain keeps generating. {@code mcplay measure SECONDS} then records tick
 * times, thread CPU, collector time and how far terrain is loaded ahead of each explorer.
 */
public final class GameplayProbe extends JavaPlugin implements Listener {
    static final int HALF = 28, LANE = 9, FLOOR = 110;
    private final List<long[]> ticks = new ArrayList<>(); // duration, interval, and since the last tick: CPU time, time spent waiting for a CPU
    private final List<Integer> ahead = new ArrayList<>();
    private final List<int[]> population = new ArrayList<>();
    private final List<Item> items = new ArrayList<>();
    private int residents, explorers, measure, clock;
    private boolean ready;
    private long lastEnd, gcStart, gcLast;
    private Map<String, long[]> cpuStart;
    private RandomAccessFile schedule;
    private final byte[] scheduleText = new byte[96];
    private long[] scheduleLast = new long[2];

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    /** Time that the server stood still for the collector. ZGC also reports its cycles, which run beside the server. */
    private static long gcMillis() {
        long total = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (!gc.getName().endsWith("Cycles")) total += Math.max(0, gc.getCollectionTime());
        }
        return total;
    }

    /** CPU time and thread count per thread name, with digits removed so that pools add up. */
    private static Map<String, long[]> threadCpu() {
        var threads = ManagementFactory.getThreadMXBean();
        var out = new TreeMap<String, long[]>();
        long[] ids = threads.getAllThreadIds();
        var infos = threads.getThreadInfo(ids);
        for (int i = 0; i < ids.length; i++) {
            long ns = threads.getThreadCpuTime(ids[i]);
            if (infos[i] == null || ns < 0) continue;
            long[] sum = out.computeIfAbsent(infos[i].getThreadName().replaceAll("\\d+", "N"), k -> new long[2]);
            sum[0] += ns;
            sum[1]++;
        }
        return out;
    }

    /**
     * CPU time of the server thread and the time it waited for a CPU, in ns, or zeros on other systems than Linux. The kernel
     * writes the file anew for every read from its start.
     */
    private long[] schedule() {
        if (schedule == null) return new long[2];
        try {
            schedule.seek(0);
            String[] parts = new String(scheduleText, 0, schedule.read(scheduleText), StandardCharsets.US_ASCII).split(" ");
            return new long[] {Long.parseLong(parts[0]), Long.parseLong(parts[1])};
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Must run on the server thread, because the file belongs to the thread that opens it. */
    private void openSchedule() {
        File file = new File("/proc/thread-self/schedstat");
        try {
            if (schedule == null && file.canRead()) schedule = new RandomAccessFile(file, "r");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        scheduleLast = schedule();
    }

    private static double lane(int resident) {
        return -HALF + 2 + resident * LANE + 0.5;
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender()) return false;
        if (args.length == 3 && args[0].equals("setup") && !ready) {
            residents = Integer.parseInt(args[1]);
            explorers = Integer.parseInt(args[2]);
            setup(Bukkit.getWorlds().get(0));
            return true;
        }
        if (args.length == 2 && args[0].equals("measure") && ready && measure == 0) {
            ticks.clear();
            ahead.clear();
            population.clear();
            cpuStart = threadCpu();
            gcStart = gcLast = gcMillis();
            lastEnd = 0;
            openSchedule();
            measure = Integer.parseInt(args[1]) * 20;
            getLogger().info("GAMEPLAY_MEASURE");
            return true;
        }
        return false;
    }

    private void setup(World world) {
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        world.setTime(18000);
        int size = Math.max(7, residents) * LANE;
        for (int x = -HALF - 2; x <= HALF + 2; x++) for (int z = -HALF - 1; z < -HALF - 1 + size; z++) {
            for (int y = FLOOR + 1; y < FLOOR + 6; y++) world.getBlockAt(x, y, z).setType(Material.AIR, false);
            world.getBlockAt(x, FLOOR, z).setType(x % 6 == 0 && z % 6 == 0 ? Material.GLOWSTONE : Material.SMOOTH_STONE, false);
        }
        for (int i = 0; i < residents; i++) {
            Player player = player(i);
            player.setGameMode(GameMode.SURVIVAL);
            // Mobs may hunt and hit residents, but never kill them.
            player.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 4));
            player.addPotionEffect(new PotionEffect(PotionEffectType.SATURATION, PotionEffect.INFINITE_DURATION, 0));
            if (!player.teleport(new Location(world, -HALF + 0.5, FLOOR + 1, lane(i)))) throw new IllegalStateException("teleport");
        }
        for (int i = 0; i < explorers; i++) {
            Player player = player(residents + i);
            player.setGameMode(GameMode.CREATIVE);
            player.setFlying(true);
            if (!player.teleport(new Location(world, 0.5, 280, 0.5))) throw new IllegalStateException("teleport");
        }
        band(world, 0, Material.OAK_FENCE);
        spawn(world, 0, EntityType.COW, share(40));
        band(world, 1, Material.OAK_FENCE);
        spawn(world, 1, EntityType.SHEEP, share(40));
        spawn(world, 1, EntityType.CHICKEN, share(40));
        band(world, 2, Material.OAK_FENCE);
        for (int x = -HALF + 2; x < HALF - 2; x += 3)
            world.getBlockAt(x, FLOOR + 1, z(2) + 1).setType(Material.COMPOSTER, true);
        spawn(world, 2, EntityType.VILLAGER, share(30));
        // Rings of hoppers pass items around forever.
        for (int ring = 0; ring < share(12); ring++) ring(world, -HALF + 1 + ring * 4 + ring / 2, z(3) + 1);
        // Chests above hoppers that have nothing left to move.
        for (int x = -HALF; x < HALF; x += 2) {
            world.getBlockAt(x, FLOOR + 1, z(5)).setType(Material.HOPPER, false);
            world.getBlockAt(x, FLOOR + 2, z(5)).setType(Material.BARREL, false);
        }
        // Redstone lines with lamps, switched by the probe.
        for (int row = 0; row < 3; row++) for (int x = -HALF; x < HALF; x++) {
            if (x % 14 == 0) continue;
            world.getBlockAt(x, FLOOR + 1, z(4) + row * 2).setType(Material.REDSTONE_WIRE, true);
            world.getBlockAt(x, FLOOR + 1, z(4) + row * 2 + 1).setType(Material.REDSTONE_LAMP, true);
        }
        ready = true;
        // Inside the timed part of the tick, as a plugin or player action would be.
        Bukkit.getScheduler().runTaskTimer(this, () -> load(world), 1, 1);
        getLogger().info("GAMEPLAY_READY");
    }

    /** The base is sized for seven residents. Fewer residents keep fewer animals, hoppers and loose items. */
    private int share(int count) {
        return Math.max(1, Math.round(count * Math.min(residents, 7) / 7f));
    }

    private static Player player(int i) {
        return java.util.Objects.requireNonNull(Bukkit.getPlayerExact("MCTest" + i));
    }

    /** First row of the six rows between two lanes. */
    private static int z(int band) {
        return -HALF + 2 + band * LANE + 2;
    }

    private static void band(World world, int band, Material wall) {
        for (int x = -HALF; x <= HALF; x++) for (int dz = 0; dz < 6; dz++)
            if (x == -HALF || x == HALF || dz == 0 || dz == 5) world.getBlockAt(x, FLOOR + 1, z(band) + dz).setType(wall, true);
    }

    private static void spawn(World world, int band, EntityType type, int count) {
        for (int i = 0; i < count; i++) {
            var where = new Location(world, -HALF + 3 + i * 50.0 / count, FLOOR + 1, z(band) + 2.5 + i % 2);
            ((LivingEntity) world.spawnEntity(where, type)).setRemoveWhenFarAway(false);
        }
    }

    private static void ring(World world, int x, int z) {
        BlockFace[] turn = {BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH};
        for (int side = 0; side < 4; side++) for (int step = 0; step < 2; step++) {
            var block = world.getBlockAt(x, FLOOR + 1, z);
            block.setType(Material.HOPPER, false);
            Hopper data = (Hopper) block.getBlockData();
            data.setFacing(turn[side]);
            block.setBlockData(data, false);
            Container state = (Container) block.getState();
            state.getInventory().addItem(new ItemStack(Material.COBBLESTONE, 40), new ItemStack(Material.DIRT, 40));
            x += turn[side].getModX();
            z += turn[side].getModZ();
        }
    }

    private void load(World world) {
        // Without residents the explorers leave the base. Every change there would load its chunks again and stop the server until they are ready.
        if (residents == 0) return;
        clock++;
        if (clock % 10 == 0) {
            // Switch one of the three redstone rows twice a second.
            int row = clock / 10 % 3;
            Material type = clock / 30 % 2 == 0 ? Material.REDSTONE_BLOCK : Material.AIR;
            for (int x = -HALF; x < HALF; x += 14) world.getBlockAt(x, FLOOR + 1, z(4) + row * 2).setType(type, true);
        }
        if (clock % 5 == 0) {
            // Loose items next to the lanes. Different types keep them from merging into a few stacks.
            Material[] types = {Material.EGG, Material.WHEAT, Material.BEEF, Material.FEATHER, Material.LEATHER, Material.BONE};
            int n = clock / 5;
            items.add(world.dropItemNaturally(new Location(world, -HALF + 2 + n * 7 % 52, FLOOR + 2, z(5) + 2 + n % 3),
                new ItemStack(types[n % types.length])));
            if (items.size() > share(200)) items.remove(0).remove();
        }
        if (clock % 10 == 0) for (int i = 0; i < residents; i++) {
            // Each resident places and breaks blocks beside the lane.
            Location at = player(i).getLocation();
            var block = world.getBlockAt(at.getBlockX(), FLOOR + 3, at.getBlockZ());
            block.setType(block.getType() == Material.AIR ? Material.OAK_PLANKS : Material.AIR, true);
        }
    }

    @EventHandler public void tick(ServerTickEndEvent event) {
        if (!ready) return;
        World world = Bukkit.getWorlds().get(0);
        long now = System.nanoTime();
        if (measure > 0) {
            long ns = Math.round(event.getTickDuration() * 1e6), gc = gcMillis();
            long[] schedule = schedule();
            long ran = schedule[0] - scheduleLast[0], waited = schedule[1] - scheduleLast[1];
            scheduleLast = schedule;
            ticks.add(new long[] {ns, lastEnd == 0 ? 50_000_000L : now - lastEnd, ran, waited});
            if (ns > 50_000_000L) getLogger().info("GAMEPLAY_SLOW {\"tick\":" + ticks.size() + ",\"ns\":" + ns
                + ",\"gcMs\":" + (gc - gcLast) + ",\"ranMs\":" + ran / 1_000_000 + ",\"waitedMs\":" + waited / 1_000_000 + ",\"endMs\":" + System.currentTimeMillis() + "}");
            gcLast = gc;
            lastEnd = now;
            if (ticks.size() % 10 == 0) for (int i = 0; i < explorers; i++) ahead.add(ahead(player(residents + i), i));
            if (ticks.size() % 200 == 0) population.add(new int[] {world.getLoadedChunks().length, world.getEntityCount(),
                (int) world.getLivingEntities().stream().filter(e -> e instanceof org.bukkit.entity.Monster).count()});
            if (--measure == 0) report();
        }
    }

    /** Chunks already sent in the direction of flight before the first missing one. */
    private int ahead(Player player, int explorer) {
        int[] step = direction(explorer);
        int x = player.getLocation().getBlockX() >> 4, z = player.getLocation().getBlockZ() >> 4, n = 0;
        while (n < 16 && player.isChunkSent(Chunk.getChunkKey(x + step[0] * (n + 1), z + step[1] * (n + 1)))) n++;
        // Minus one if even the chunk the player is in has not arrived.
        return n == 0 && !player.isChunkSent(Chunk.getChunkKey(x, z)) ? -1 : n;
    }

    /** Must match the driver. */
    static int[] direction(int explorer) {
        int[][] all = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
        return all[explorer % 4];
    }

    private void report() {
        var cpu = new StringBuilder();
        threadCpu().forEach((name, now) -> {
            long[] before = cpuStart.getOrDefault(name, new long[2]);
            if (now[0] - before[0] > 50_000_000L) cpu.append(cpu.isEmpty() ? "" : ",").append('"').append(name.replace('"', '\''))
                .append("\":[").append((now[0] - before[0]) / 1_000_000).append(',').append(now[1]).append(']');
        });
        var types = new TreeMap<String, Integer>();
        for (Entity e : Bukkit.getWorlds().get(0).getEntities()) types.merge(e.getType().name(), 1, Integer::sum);
        var moved = new ArrayList<String>();
        for (int i = 0; i < residents + explorers; i++) {
            Location at = player(i).getLocation();
            moved.add("[" + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ() + "]");
        }
        logSwitchStatus();
        getLogger().info("GAMEPLAY_DONE {\"ns\":" + ticks.stream().map(t -> t[0]).toList()
            + ",\"intervalNs\":" + ticks.stream().map(t -> t[1]).toList() + ",\"ranNs\":" + ticks.stream().map(t -> t[2]).toList()
            + ",\"waitedNs\":" + ticks.stream().map(t -> t[3]).toList() + ",\"ahead\":" + ahead
            + ",\"population\":" + population.stream().map(Arrays::toString).toList() + ",\"gcMs\":" + (gcMillis() - gcStart)
            + ",\"threadCpuMs\":{" + cpu + "},\"processors\":" + Runtime.getRuntime().availableProcessors()
            + ",\"entities\":\"" + types + "\",\"positions\":" + moved + "}");
        // The players leave now, so the load ends as well.
        Bukkit.getScheduler().cancelTasks(this);
        ready = false;
    }

    /** Logs how often the spawn lookups were compared with the original ones, in a run with that test switch. */
    private void logSwitchStatus() {
        if (!Boolean.getBoolean("armoramc.spawnLookupsVerify")) return;
        try {
            Object status = Class.forName("org.mcserver.acceleration.SpawnLookups").getMethod("status").invoke(null);
            getLogger().info("GAMEPLAY_STATUS " + status);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Not an ArmoraMC server, or one without the switch.
        }
    }
}
