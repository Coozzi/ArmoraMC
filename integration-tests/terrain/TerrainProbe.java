package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.mcserver.acceleration.BlockCounting;
import org.mcserver.acceleration.CleanLoadedChunks;
import org.mcserver.acceleration.DirectSectionDecode;
import org.mcserver.acceleration.NativeEngine;
import org.mcserver.acceleration.PaletteGrowth;
import org.mcserver.acceleration.SectionPalettes;

/** One bounded sequence per JVM on a disposable normal Overworld. */
public final class TerrainProbe extends JavaPlugin implements Listener {
    private static final int COUNT = 96;
    private static final boolean DEFER = Boolean.getBoolean("armoramc.deferTerrainReport");
    private static final boolean TRACK_GROWTH = Boolean.getBoolean("armoramc.trackPaletteGrowth");
    private static final boolean EDITS = Boolean.getBoolean("armoramc.terrainEdits");
    private final long[] latency = new long[COUNT];
    private final long[] ticks = new long[6000];
    private final Chunk[] chunks = new Chunk[COUNT];
    private final OperatingSystemMXBean os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private boolean measuring, busy;
    private int submitted, complete, count;
    private long peakHeap, begin, cpu;
    private long[] before;
    private long[] cleanBefore;
    private long[] blockCountBefore;
    private long[] directBefore;
    private long nativeBlockBefore;
    private long eligibleGrowthBefore, nativeGrowthBefore;
    private SaveTrace trace;
    private FlushFollow follow;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override public void onDisable() {
        if (trace != null) trace.close();
    }

    @EventHandler public void tick(ServerTickEndEvent event) {
        if (measuring) ticks[count++] = Math.round(event.getTickDuration() * 1e6);
        else if (follow != null && !follow.complete()) follow.record(Math.round(event.getTickDuration() * 1e6));
    }

    private static final class EditPattern {
        static Material[] materials() {
            return new Material[] {
                Material.WHITE_CONCRETE, Material.ORANGE_CONCRETE, Material.MAGENTA_CONCRETE, Material.LIGHT_BLUE_CONCRETE,
                Material.YELLOW_CONCRETE, Material.LIME_CONCRETE, Material.PINK_CONCRETE, Material.GRAY_CONCRETE,
                Material.LIGHT_GRAY_CONCRETE, Material.CYAN_CONCRETE, Material.PURPLE_CONCRETE, Material.BLUE_CONCRETE,
                Material.BROWN_CONCRETE, Material.GREEN_CONCRETE, Material.RED_CONCRETE, Material.BLACK_CONCRETE
            };
        }
    }

    private static Material marker(int i) {
        return (i & 1) == 0 ? Material.GRANITE : Material.BRICKS;
    }

    private void request(World world, boolean generate) {
        int i = submitted++;
        // Plugin tickets also load neighbours. Leave two intervening chunks.
        int x = 1601 + 3 * (i % 10), z = 1601 + 3 * (i / 10);
        if (world.isChunkLoaded(x, z)) throw new IllegalStateException("Unexpected hot chunk " + i);
        long start = System.nanoTime();
        world.getChunkAtAsync(x, z, generate).whenComplete((chunk, error) -> {
            long elapsed = System.nanoTime() - start;
            if (error != null || chunk == null || !Bukkit.isPrimaryThread()
                    || chunk.getX() != x || chunk.getZ() != z || !chunk.addPluginChunkTicket(this)) {
                getLogger().severe("Invalid terrain callback " + i);
                return;
            }
            if (generate) chunk.getBlock(5, 304, 7).setType(marker(i), false);
            if (chunk.getBlock(5, 304, 7).getType() != marker(i)) {
                getLogger().severe("Missing terrain marker " + i);
                return;
            }
            // A fresh, distinct edit proves that the reload flush itself persisted the block.
            if (DEFER && !generate) chunk.getBlock(5, 304, 7).setType(marker(i ^ 1), false);
            latency[i] = elapsed;
            chunks[i] = chunk;
            complete++;
        });
    }

    // Outside the timed window. Sample every section, including air and underground biomes.
    private String fingerprint(World world) {
        var digest = new java.util.zip.CRC32();
        for (Chunk chunk : chunks) {
            for (int y = world.getMinHeight(); y < world.getMaxHeight(); y += 16) {
                var block = chunk.getBlock(5, y + 1, 7);
                var value = block.getType().name() + "/" + block.getBiome().getKey() + "\n";
                digest.update(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return Long.toHexString(digest.getValue());
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || busy || args.length != 1) return false;
        boolean generate = args[0].equals("generate");
        if (!generate && !args[0].equals("load")) return false;
        busy = true;
        World world = Bukkit.getWorlds().getFirst();
        marker(0).createBlockData();
        if (EDITS && (generate || !DEFER || !Boolean.getBoolean("armoramc.trackFlushPriority")))
            throw new IllegalArgumentException("Edit replay needs a deferred load run");
        Material[] colors = EDITS ? EditPattern.materials() : null;
        if (EDITS) for (Material type : colors) type.createBlockData();
        new BukkitRunnable() {
            private long save, elapsed, used, primaryHeap;
            private long[] after;
            private org.mcserver.acceleration.PostFlushBudget budget;
            private final long[] edits = EDITS ? new long[COUNT] : null;
            private int edited;

            private void edit(Chunk chunk) {
                long start = System.nanoTime();
                for (int z = 0; z < 16; ++z) {
                    for (int x = 0; x < 16; ++x) {
                        chunk.getBlock(x, 308, z).setType(colors[x], false);
                    }
                }
                for (int z = 1; z < 16; z += 2) {
                    for (int x = 0; x < 16; ++x) {
                        chunk.getBlock(x, 308, z).setType(Material.AIR, false);
                    }
                }
                edits[edited++] = System.nanoTime() - start;
            }

            @Override public void run() {
                if (save != 0 && !measuring) {
                    peakHeap = Math.max(peakHeap, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                    if (follow.complete()) {
                        String result = follow.report(System.nanoTime() - begin, os.getProcessCpuTime() - cpu, peakHeap);
                        if (DEFER) report();
                        getLogger().info(result);
                        cancel();
                    }
                    return;
                }
                if (save != 0) {
                    measuring = false;
                    elapsed = System.nanoTime() - begin;
                    used = os.getProcessCpuTime() - cpu;
                    primaryHeap = peakHeap;
                    after = SectionPalettes.counters();
                    if (DEFER) return;
                    long reportStart = System.nanoTime();
                    if (trace != null) {
                        try {
                            getLogger().info("TERRAIN_TRACE " + trace.finish());
                        } catch (java.io.IOException error) {
                            throw new java.io.UncheckedIOException(error);
                        } finally {
                            trace.close();
                            trace = null;
                        }
                    }
                    report();
                    if (follow == null) cancel();
                    else follow.reported(reportStart);
                    return;
                }
                if (!measuring) {
                    if (Boolean.getBoolean("armoramc.profileSaveStages")) {
                        trace = new SaveTrace();
                        trace.startRecording();
                    }
                    if (EDITS) {
                        var level = ((org.bukkit.craftbukkit.CraftWorld) world).getHandle();
                        budget = ((ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel)
                            level).moonrise$getChunkTaskScheduler().armora$postFlush;
                        budget.resetMeasurements();
                    }
                    before = SectionPalettes.counters();
                    cleanBefore = CleanLoadedChunks.TRACK ? CleanLoadedChunks.counters() : null;
                    blockCountBefore = BlockCounting.TRACK ? BlockCounting.counters() : null;
                    directBefore = DirectSectionDecode.TRACK ? DirectSectionDecode.counters() : null;
                    nativeBlockBefore = NativeEngine.INSTANCE.blockCountCalls();
                    if (TRACK_GROWTH) {
                        eligibleGrowthBefore = PaletteGrowth.eligibleCalls();
                        nativeGrowthBefore = NativeEngine.INSTANCE.growthCalls();
                    }
                    cpu = os.getProcessCpuTime();
                    begin = System.nanoTime();
                    measuring = true;
                    getLogger().info("TERRAIN_START");
                }
                if (count >= ticks.length - 1) {
                    measuring = false;
                    cancel();
                    throw new IllegalStateException("Terrain timeout");
                }
                peakHeap = Math.max(peakHeap, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                // Replay in request order, at most one batch per tick, even if callbacks bunch up.
                if (EDITS && edited < COUNT && chunks[edited] != null) {
                    edit(chunks[edited]);
                    if (edited == COUNT) return; // Keep the last edit out of the blocking flush tick.
                }
                if (complete == COUNT && (!EDITS || edited == COUNT)) {
                    if (Boolean.getBoolean("armoramc.trackFlushPriority")) follow = new FlushFollow(world, cleanBefore);
                    if (trace != null) trace.begin();
                    long start = System.nanoTime();
                    if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush"))
                        throw new IllegalStateException("Flush failed");
                    save = System.nanoTime() - start;
                    if (follow != null) follow.returned();
                    if (trace != null) trace.end(save);
                } else if (submitted < COUNT && submitted - complete < 4 && count % 2 == 0) {
                    request(world, generate);
                }
            }

            private static long[] delta(long[] after, long[] start) {
                if (start == null) return after;
                long[] out = new long[after.length];
                for (int i = 0; i < after.length; i++) out[i] = after[i] - start[i];
                return out;
            }

            private void report() {
                getLogger().info("TERRAIN_LATENCY " + Arrays.toString(latency));
                for (int i = 0; i < count; i += 100)
                    getLogger().info("TERRAIN_TICKS " + Arrays.toString(Arrays.copyOfRange(ticks, i, Math.min(count, i + 100))));
                getLogger().info("TERRAIN_DONE " + generate + " " + SectionPalettes.ENABLED + " "
                        + elapsed + " " + used + " " + primaryHeap + " " + save + " " + (after[0] - before[0])
                        + " " + (after[1] - before[1]) + " " + fingerprint(world));
                if (EDITS) {
                    getLogger().info("TERRAIN_EDITS " + Arrays.toString(edits) + "|"
                        + org.mcserver.acceleration.PostFlushBudget.ENABLED + "|"
                        + Arrays.toString(budget.snapshot()));
                }
                if (TRACK_GROWTH) {
                    getLogger().info("TERRAIN_GROWTH eligible=" + (PaletteGrowth.eligibleCalls() - eligibleGrowthBefore)
                        + " native=" + (NativeEngine.INSTANCE.growthCalls() - nativeGrowthBefore)
                        + " " + NativeEngine.INSTANCE.status());
                }
                if (BlockCounting.TRACK || DirectSectionDecode.TRACK) {
                    long[] bc = delta(BlockCounting.counters(), blockCountBefore);
                    long[] dd = delta(DirectSectionDecode.counters(), directBefore);
                    long nbc = NativeEngine.INSTANCE.blockCountCalls() - nativeBlockBefore;
                    getLogger().info("TERRAIN_STAGE2 " + Arrays.toString(bc) + "|" + Arrays.toString(dd) + "|" + nbc + "|" + NativeEngine.INSTANCE.status());
                }
            }
        }.runTaskTimer(this, 60L, 1L);
        return true;
    }
}
