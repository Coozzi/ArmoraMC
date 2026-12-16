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
import java.lang.management.ManagementFactory;
import java.lang.management.GarbageCollectorMXBean;
import com.sun.management.OperatingSystemMXBean;
import com.destroystokyo.paper.event.server.ServerTickEndEvent;

public final class Probe extends JavaPlugin implements Listener {
    private static final int CHUNK_MIN = 1600;
    private static final int CHUNK_SIDE = 4;

    // Vary entropy independently of the 12 measured edits. Replay the same material
    // sequence on restart to check every prepared position without keeping the world.
    private static int variedBlocks(org.bukkit.World world, boolean verify) {
        Material[] palette = {Material.STONE, Material.GRANITE, Material.DIORITE, Material.ANDESITE,
                Material.OBSIDIAN, Material.DEEPSLATE, Material.COBBLESTONE, Material.BRICKS};
        var random = new java.util.Random(2662);
        int count = 0;
        for (int dx = 0; dx < CHUNK_SIDE; dx++) {
            for (int dz = 0; dz < CHUNK_SIDE; dz++) {
                for (int i = 0; i < dz * 4096; i++) {
                    var block = world.getBlockAt((CHUNK_MIN + dx) * 16 + (i & 15), 32 + (i >> 8),
                            (CHUNK_MIN + dz) * 16 + ((i >> 4) & 15));
                    var material = palette[random.nextInt(palette.length)];
                    if (verify) {
                        if (block.getType() != material) throw new IllegalStateException("Varied block mismatch");
                    } else {
                        block.setType(material, false);
                    }
                    count++;
                }
            }
        }
        return count;
    }
    private int hits;
    private final long[] sample = new long[120];
    private int sampleIndex = sample.length;
    private ProfileRun profile;
    private boolean generateComplete;
    private boolean storageComplete;
    private static final boolean TRACK_FLUSH = Boolean.getBoolean("armoramc.trackWorldFlush");
    private boolean marking;
    private int eventOrder;

    @EventHandler
    public void worldSaved(org.bukkit.event.world.WorldSaveEvent event) {
        if (!marking && (!TRACK_FLUSH || profile == null || !profile.inFlush)) return;
        var world = event.getWorld();
        int digit = switch (world.getEnvironment()) {
            case NORMAL -> 1;
            case NETHER -> 2;
            case THE_END -> 3;
            default -> 9;
        };
        eventOrder = Bukkit.isPrimaryThread() && eventOrder < 1000 ? eventOrder * 10 + digit : 9999;
        if (marking) {
            world.getPersistentDataContainer().set(new org.bukkit.NamespacedKey(this, "flush_marker"),
                    org.bukkit.persistence.PersistentDataType.STRING, "saved-" + world.getEnvironment().name());
        }
    }

    private boolean checkMarkers() {
        var worlds = Bukkit.getWorlds();
        var key = new org.bukkit.NamespacedKey(this, "flush_marker");
        return worlds.size() == 3 && worlds.stream().allMatch(w -> ("saved-" + w.getEnvironment().name())
                .equals(w.getPersistentDataContainer().get(key, org.bukkit.persistence.PersistentDataType.STRING)));
    }
    @EventHandler public void tick(ServerTickEndEvent event) {
        if (profile != null) profile.collectTick(event);
        else if (sampleIndex < sample.length) sample[sampleIndex++] = Math.round(event.getTickDuration() * 1e6);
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
            if (args.length == 1 && args[0].equals("flush-marker") && TRACK_FLUSH && profile == null) {
                // Nested command dispatch can queue the save until this handler returns.
                Bukkit.getScheduler().runTask(this, () -> {
                    eventOrder = 0;
                    marking = true;
                    try {
                        boolean ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush");
                        getLogger().info("FLUSH_MARKER saved=" + (ok && checkMarkers()) + " order=" + eventOrder);
                    } finally {
                        marking = false;
                    }
                });
                return true;
            }
            if (args.length == 1 && args[0].equals("flush-verify")) {
                getLogger().info("FLUSH_VERIFY restored=" + checkMarkers());
                return true;
            }
            if (args.length == 1 && args[0].equals("deflatemode")) {
                try {
                    var type = Class.forName("org.mcserver.monitoring.SaveStage");
                    getLogger().info("DEFLATE_MODE fast=" + type.getField("FAST_DEFLATE").getBoolean(null));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    getLogger().severe("DEFLATE_MODE unavailable: " + e.getClass().getSimpleName());
                }
                return true;
            }
            if (args.length == 1 && args[0].equals("flushmode")) {
                try {
                    var type = Class.forName("ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO$RegionDataController");
                    var enabled = type.getDeclaredField("SIGNAL_FLUSH");
                    enabled.setAccessible(true);
                    getLogger().info("FLUSH_MODE signal=" + enabled.getBoolean(null));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    getLogger().severe("FLUSH_MODE unavailable: " + e.getClass().getSimpleName());
                }
                return true;
            }
            if (args.length == 1 && args[0].equals("readout")) {
                // Only the Java control experiment uses this ArmoraMC-specific test hook.
                try {
                    var cache = Class.forName("ca.spottedleaf.moonrise.patches.bitstorage.PaletteReadoutCache");
                    var disabled = cache.getDeclaredField("DISABLE_UNIFORM_READOUT");
                    disabled.setAccessible(true);
                    getLogger().info("READOUT specialized=" + !disabled.getBoolean(null));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    getLogger().severe("READOUT unavailable: " + e.getClass().getSimpleName());
                }
                return true;
            }
            var world = Bukkit.getWorlds().getFirst();
            if (args.length == 1 && args[0].equals("autosavestatus")) {
                try {
                    var manager = ((org.bukkit.craftbukkit.CraftWorld) world).getHandle()
                            .moonrise$getChunkTaskScheduler().chunkHolderManager;
                    getLogger().info("AUTOSAVE_STATUS " + manager.getClass().getMethod("armora$autosaveStatus").invoke(manager));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    getLogger().severe("AUTOSAVE_STATUS unavailable: " + e.getClass().getSimpleName());
                }
                return true;
            }
            boolean center = args.length == 2 && args[1].equals("center");
            boolean varied = args.length == 2 && args[1].equals("varied");
            if ((args.length == 1 || center || varied) && args[0].equals("verify-storage")) {
                int offset = center ? 8 : 0;
                if (profile != null || generateComplete || storageComplete)
                    throw new IllegalStateException("Verification requires a restarted fixture");
                int checked = 0;
                for (int cx = CHUNK_MIN; cx < CHUNK_MIN + CHUNK_SIDE; cx++) {
                    for (int cz = CHUNK_MIN; cz < CHUNK_MIN + CHUNK_SIDE; cz++) {
                        if (!world.isChunkGenerated(cx, cz)) {
                            getLogger().severe("RELOAD failed: missing chunk " + cx + "," + cz);
                            return true;
                        }
                        for (int layer = 0; layer < 12; layer++) {
                            int y = 112 + 16 * layer;
                            int x = cx * 16 + offset, z = cz * 16 + offset;
                            if (world.getBlockAt(x, y, z).getType() != Material.AIR
                                    || world.getBlockAt(x, y, z + 1).getType() != Material.STONE) {
                                getLogger().severe("RELOAD failed: incorrect blocks at " + cx + "," + y + "," + cz);
                                return true;
                            }
                            checked += 2;
                        }
                    }
                }
                if (varied) checked += variedBlocks(world, true);
                getLogger().info("RELOAD blocks=" + checked);
                return true;
            }
            var marker = world.getBlockAt(2, 100, 2);
            if (args.length == 1 && args[0].equals("profile")) {
                if (profile != null) throw new IllegalStateException("Profile already running");
                profile = new ProfileRun(world, RunKind.PROFILE);
                profile.start();
                return true;
            }
            if (args.length == 1 && args[0].equals("generate")) {
                if (profile != null || generateComplete || storageComplete)
                    throw new IllegalStateException("Generate run already started or another run is active");
                profile = new ProfileRun(world, RunKind.GENERATE);
                profile.start();
                return true;
            }
            boolean storage = args.length > 0 && args[0].equals("storage");
            boolean centerTrace = args.length == 3 && args[2].equals("center");
            boolean variedTrace = args.length == 3 && args[2].equals("varied");
            boolean traceSaves = storage && (args.length == 2 || centerTrace || variedTrace) && args[1].equals("trace");
            boolean checkpoint = storage && args.length == 3 && args[1].equals("checkpoint");
            boolean soak = checkpoint || (storage && args.length == 3 && args[1].equals("soak"));
            if (traceSaves || soak || (storage && (args.length == 1 || varied))) {
                if (profile != null || !generateComplete || storageComplete)
                    throw new IllegalStateException("Storage requires a completed generate run and may run only once");
                int windows = soak ? Integer.parseInt(args[2]) : 1;
                if (soak && (windows < 2 || windows > 100))
                    throw new IllegalArgumentException("Expected 2 to 100 storage windows");
                profile = new ProfileRun(world, RunKind.STORAGE);
                profile.varied = varied || variedTrace || soak;
                if (soak) profile.soakTicks = new long[windows * ProfileRun.MEASURED_TICKS];
                if (checkpoint) profile.checkpoint = new Checkpoint(world);
                if (centerTrace) profile.editOffset = 8;
                if (traceSaves) profile.trace = new SaveTrace();
                profile.start();
                return true;
            }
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

    // Test-only ArmoraMC references stay out of the ordinary Purpur workload.
    private final class Checkpoint {
        private long start, beforeFlush, background, duringFlush;
        private int saves;

        Checkpoint(org.bukkit.World world) {
            var chunks = ((org.bukkit.craftbukkit.CraftWorld) world).getHandle().paperConfig().chunks;
            getLogger().info("CHECKPOINT interval=" + chunks.autoSaveInterval.value()
                    + " cap=" + chunks.maxAutoSaveChunksPerTick + " lead=9");
        }

        private long eligible() {
            String status = org.mcserver.acceleration.NativeEngine.INSTANCE.status();
            return Long.parseLong(status.split(" eligible=")[1].split(" ")[0]);
        }

        void edited() {
            start = eligible();
        }

        void flushing() {
            beforeFlush = eligible();
            background += beforeFlush - start;
        }

        void flushed() {
            duringFlush += eligible() - beforeFlush;
            ++saves;
        }

        void report() {
            getLogger().info("CHECKPOINT_DONE saves=" + saves + " before=" + background + " during=" + duringFlush);
        }
    }

    private final class ProfileRun {
        private static final int WARMUP_TICKS = 100;
        private static final int MEASURED_TICKS = 120;
        private int editOffset;
        private boolean varied;
        private long[] soakTicks;
        private int completedWindows;
        private final RunKind kind;
        private final org.bukkit.World world;
        private final long[] tickNs = new long[MEASURED_TICKS];
        private final GarbageCollectorMXBean[] collectors = ManagementFactory.getGarbageCollectorMXBeans().toArray(GarbageCollectorMXBean[]::new);
        private final long[] gcCounts = new long[collectors.length];
        private final long[] gcTimes = new long[collectors.length];
        private final BukkitRunnable runner;
        private int step;
        private int collectedTicks;
        private int chunks;
        private boolean measuring;
        private long genNs;
        private long editNs;
        private long saveNs;
        private long elapsedStart;
        private long cpuStart;
        private long heapUsed;
        private long gcCount;
        private long gcMs;
        private SaveTrace trace;
        private Checkpoint checkpoint;
        private boolean inFlush;
        private final long[][] flushes = TRACK_FLUSH ? new long[12][] : null;

        private ProfileRun(org.bukkit.World world, RunKind kind) {
            this.world = world;
            this.kind = kind;
            this.runner = new BukkitRunnable() {
                private int warmup;
                private boolean storagePrepared;
                @Override public void run() {
                    if (kind == RunKind.STORAGE && !storagePrepared) {
                        int prepared = varied ? variedBlocks(world, false) : 0;
                        if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush")) {
                            finishWithError("setup save-all failed");
                            cancel();
                            return;
                        }
                        storagePrepared = true;
                        if (trace != null) {
                            try {
                                trace.startRecording();
                            } catch (RuntimeException e) {
                                finishWithError("Recording unavailable: " + e.getClass().getSimpleName());
                                cancel();
                                return;
                            }
                        }
                        getLogger().info("STORAGE_READY offset=" + editOffset + (varied ? " varied=" + prepared : ""));
                    }
                    if (kind == RunKind.GENERATE && warmup == WARMUP_TICKS - 1) {
                        for (int cx = CHUNK_MIN; cx < CHUNK_MIN + CHUNK_SIDE; cx++) {
                            for (int cz = CHUNK_MIN; cz < CHUNK_MIN + CHUNK_SIDE; cz++) {
                                if (world.isChunkGenerated(cx, cz)) {
                                    finishWithError("Generate chunk already generated: " + cx + "," + cz);
                                    cancel();
                                    return;
                                }
                            }
                        }
                    }
                    if (warmup < WARMUP_TICKS) {
                        warmup++;
                        return;
                    }
                    if (step == MEASURED_TICKS) {
                        if (collectedTicks != MEASURED_TICKS) {
                            finishWithError("Expected 120 tick samples, got " + collectedTicks);
                            cancel();
                            return;
                        }
                        finish();
                        if (profile == null) {
                            cancel();
                            return;
                        }
                    }
                    if (step == 0) beginMeasurement();
                    performStep();
                    step++;
                }
            };
        }

        private void start() { runner.runTaskTimer(Probe.this, 1L, 1L); }

        private void collectTick(ServerTickEndEvent event) {
            if (!measuring) return;
            if (collectedTicks >= MEASURED_TICKS) {
                finishWithError("Received more than 120 tick samples");
                runner.cancel();
                return;
            }
            long elapsed = Math.round(event.getTickDuration() * 1e6);
            if (trace != null) trace.tickEnd(elapsed);
            tickNs[collectedTicks++] = elapsed;
        }

        private void beginMeasurement() {
            elapsedStart = System.nanoTime();
            cpuStart = processCpuTime();
            snapshotGc();
            measuring = true;
        }

        private void performStep() {
            if (kind == RunKind.GENERATE && step % 7 == 0 && chunks < CHUNK_SIDE * CHUNK_SIDE) {
                int index = step / 7;
                int cx = CHUNK_MIN + index / CHUNK_SIDE;
                int cz = CHUNK_MIN + index % CHUNK_SIDE;
                long start = System.nanoTime();
                var chunk = world.getChunkAt(cx, cz);
                genNs += System.nanoTime() - start;
                if (!chunk.addPluginChunkTicket(Probe.this)) {
                    finishWithError("Could not pin chunk: " + cx + "," + cz);
                    runner.cancel();
                    return;
                }
                chunks++;
            }
            if (kind == RunKind.STORAGE && step == 0) {
                for (int cx = CHUNK_MIN; cx < CHUNK_MIN + CHUNK_SIDE; cx++) {
                    for (int cz = CHUNK_MIN; cz < CHUNK_MIN + CHUNK_SIDE; cz++) {
                        if (!world.isChunkLoaded(cx, cz)) {
                            finishWithError("Storage chunk not loaded: " + cx + "," + cz);
                            runner.cancel();
                            return;
                        }
                        chunks++;
                    }
                }
            }
            if (kind == RunKind.PROFILE && step == 0) {
                long start = System.nanoTime();
                for (int cx = CHUNK_MIN; cx < CHUNK_MIN + CHUNK_SIDE; cx++) {
                    for (int cz = CHUNK_MIN; cz < CHUNK_MIN + CHUNK_SIDE; cz++) {
                        if (world.isChunkGenerated(cx, cz)) {
                            finishWithError("Profile chunk already generated: " + cx + "," + cz);
                            runner.cancel();
                            return;
                        }
                    }
                }
                for (int cx = CHUNK_MIN; cx < CHUNK_MIN + CHUNK_SIDE; cx++) {
                    for (int cz = CHUNK_MIN; cz < CHUNK_MIN + CHUNK_SIDE; cz++) {
                        world.getChunkAt(cx, cz);
                        chunks++;
                    }
                }
                genNs = System.nanoTime() - start;
            }
            if (kind != RunKind.GENERATE && step % 10 == 0) {
                long editStart = System.nanoTime();
                int y = 112 + 16 * (step / 10);
                for (int cx = CHUNK_MIN; cx < CHUNK_MIN + CHUNK_SIDE; cx++) {
                    for (int cz = CHUNK_MIN; cz < CHUNK_MIN + CHUNK_SIDE; cz++) {
                        int x = cx * 16 + editOffset;
                        int z = cz * 16 + editOffset;
                        world.getBlockAt(x, y, z).setType(Material.GOLD_BLOCK, false);
                        world.getBlockAt(x, y, z).setType(Material.AIR, false);
                        // Alternate materials so every repeated window changes persistent data.
                        boolean alternate = soakTicks != null && (soakTicks.length / MEASURED_TICKS - completedWindows) % 2 == 0;
                        world.getBlockAt(x, y, z + 1).setType(alternate ? Material.GRANITE : Material.STONE, false);
                    }
                }
                editNs += System.nanoTime() - editStart;
                if (checkpoint != null) checkpoint.edited();
            }
            if (kind != RunKind.GENERATE && step % 10 == (checkpoint == null ? 0 : 9)) {
                if (checkpoint != null) checkpoint.flushing();
                if (trace != null) trace.begin();
                if (TRACK_FLUSH) {
                    eventOrder = 0;
                    inFlush = true;
                }
                long saveStart = System.nanoTime();
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush")) {
                    finishWithError("save-all failed");
                    runner.cancel();
                    return;
                }
                long elapsed = System.nanoTime() - saveStart;
                if (TRACK_FLUSH) {
                    inFlush = false;
                    long[] counters = org.mcserver.acceleration.WorldFlush.lastSample();
                    if (counters == null || checkpoint == null) throw new IllegalStateException("Missing world flush timing");
                    long[] row = Arrays.copyOf(counters, 11);
                    row[8] = eventOrder;
                    row[9] = elapsed;
                    flushes[step / 10] = row;
                }
                saveNs += elapsed;
                if (trace != null) trace.end(elapsed);
                if (checkpoint != null) checkpoint.flushed();
            }
        }

        private long processCpuTime() {
            java.lang.management.OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
            return bean instanceof OperatingSystemMXBean os ? os.getProcessCpuTime() : -1L;
        }

        private void snapshotGc() {
            for (int i = 0; i < collectors.length; i++) {
                gcCounts[i] = collectors[i].getCollectionCount();
                gcTimes[i] = collectors[i].getCollectionTime();
            }
        }

        private void finishWithError(String message) {
            if (trace != null) trace.close();
            measuring = false;
            profile = null;
            if (kind == RunKind.GENERATE || kind == RunKind.STORAGE) releaseTickets();
            getLogger().severe("PROFILE failed: " + message);
        }

        private void finish() {
            measuring = false;
            long elapsed = System.nanoTime() - elapsedStart;
            long cpuEnd = processCpuTime();
            Runtime runtime = Runtime.getRuntime();
            heapUsed = runtime.totalMemory() - runtime.freeMemory();
            for (int i = 0; i < collectors.length; i++) {
                long count = collectors[i].getCollectionCount();
                long time = collectors[i].getCollectionTime();
                if (count >= 0 && gcCounts[i] >= 0) gcCount += count - gcCounts[i];
                if (time >= 0 && gcTimes[i] >= 0) gcMs += time - gcTimes[i];
            }
            if (soakTicks != null) System.arraycopy(tickNs, 0, soakTicks, completedWindows * MEASURED_TICKS, MEASURED_TICKS);
            if (TRACK_FLUSH && checkpoint != null) {
                for (int i = 0; i < flushes.length; i++) flushes[i][10] = tickNs[10 * i + 9];
                getLogger().info("WORLD_FLUSH " + Arrays.deepToString(flushes));
            }
            Arrays.sort(tickNs);
            long sum = 0;
            for (long value : tickNs) sum += value;
            long mean = sum / MEASURED_TICKS;
            long cpu = cpuStart >= 0 && cpuEnd >= 0 ? cpuEnd - cpuStart : -1L;
            if (trace != null) {
                try (SaveTrace active = trace) {
                    getLogger().info("SAVE_TRACE " + active.finish());
                } catch (java.io.IOException | RuntimeException ex) {
                    finishWithError("Recording failed: " + ex.getClass().getSimpleName());
                    return;
                }
            }
            getLogger().info("PROFILE ticks=120 saves=" + (kind == RunKind.GENERATE ? 0 : 12) + " chunks=" + chunks + " genNs=" + genNs + " editNs=" + editNs + " saveNs=" + saveNs
                    + " tickMeanNs=" + mean + " tickP95Ns=" + tickNs[113] + " tickP99Ns=" + tickNs[118] + " tickMaxNs=" + tickNs[119]
                    + " elapsedNs=" + elapsed + " cpuNs=" + cpu + " heapUsedBytes=" + heapUsed + " gcCount=" + gcCount + " gcMs=" + gcMs);
            if (soakTicks != null) {
                completedWindows++;
                if (completedWindows * MEASURED_TICKS < soakTicks.length) {
                    step = collectedTicks = chunks = 0;
                    editNs = saveNs = 0L;
                    return;
                }
                Arrays.sort(soakTicks);
                int count = soakTicks.length;
                long slow = Arrays.stream(soakTicks).filter(ns -> ns > 50_000_000L).count();
                if (checkpoint != null) checkpoint.report();
                getLogger().info("SOAK_DONE windows=" + completedWindows + " ticks=" + count
                        + " p95Ns=" + soakTicks[(95 * count - 1) / 100] + " p99Ns=" + soakTicks[(99 * count - 1) / 100]
                        + " maxNs=" + soakTicks[count - 1] + " overBudget=" + slow);
            }
            if (kind == RunKind.GENERATE) generateComplete = chunks == 16;
            if (kind == RunKind.STORAGE) {
                releaseTickets();
                storageComplete = true;
            }
            profile = null;
        }

        private void releaseTickets() {
            for (int cx = CHUNK_MIN; cx < CHUNK_MIN + CHUNK_SIDE; cx++)
                for (int cz = CHUNK_MIN; cz < CHUNK_MIN + CHUNK_SIDE; cz++)
                    world.removePluginChunkTicket(cx, cz, Probe.this);
        }
    }

    private enum RunKind { PROFILE, GENERATE, STORAGE }
}
