package org.mcserver.acceleration;

import ca.spottedleaf.moonrise.common.list.ShortList;
import ca.spottedleaf.moonrise.patches.block_counting.BlockCountingBitStorage;
import ca.spottedleaf.moonrise.patches.block_counting.BlockCountingEntry;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import ca.spottedleaf.moonrise.patches.nbt_rw.FastNBTParser;
import com.mojang.serialization.Codec;
import com.sun.management.ThreadMXBean;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.InflaterInputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.BitStorage;
import net.minecraft.util.FastBufferedInputStream;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.MissingPaletteEntryException;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.material.FluidState;

/** Differential verification and steady-state 4-bit microbenchmark for BlockCounting & mc_count_palette4. */
public final class NativeBlockCountChecks {
    private static volatile long SINK;
    private static final int WARMUP = 3;
    private static final int PASSES = 9;

    private static Field fNonEmpty, fFluid, fTickBlock, fTickFluid, fSpecial, fTickList;
    private static Strategy<BlockState> blockStrategy;
    private static Strategy<Holder<Biome>> biomeStrategy;
    private static Holder<Biome> dummyBiome;
    private static BlockState air;

    private static void initMinecraft() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        blockStrategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        air = Blocks.AIR.defaultBlockState();
        IdMapper<Holder<Biome>> biomeIds = new IdMapper<>();
        dummyBiome = Holder.direct(null);
        biomeIds.add(dummyBiome);
        biomeStrategy = Strategy.createForBiomes(biomeIds);
        fNonEmpty = LevelChunkSection.class.getDeclaredField("nonEmptyBlockCount");
        fFluid = LevelChunkSection.class.getDeclaredField("fluidCount");
        fTickBlock = LevelChunkSection.class.getDeclaredField("tickingBlockCount");
        fTickFluid = LevelChunkSection.class.getDeclaredField("tickingFluidCount");
        fSpecial = LevelChunkSection.class.getDeclaredField("specialCollidingBlocks");
        fTickList = LevelChunkSection.class.getDeclaredField("tickingBlocks");
        for (Field f : new Field[]{fNonEmpty, fFluid, fTickBlock, fTickFluid, fSpecial, fTickList}) f.setAccessible(true);
    }

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private record Counts(short nonEmpty, short fluid, short tickingBlock, short tickingFluid, short special, short[] coords) {}

    private static Counts moonriseRef(SimpleBitStorage storage, Palette<BlockState> palette) {
        short nonEmpty = 0, fluid = 0, tickingBlock = 0, tickingFluid = 0, special = 0;
        ShortList list = new ShortList();
        List<BlockCountingEntry> counts = ((BlockCountingBitStorage) storage).moonrise$countBlocks(palette);
        for (BlockCountingEntry entry : counts) {
            int c = entry.count;
            BlockState state = entry.state;
            if (state.isAir()) continue;
            if (CollisionUtil.isSpecialCollidingBlock(state)) special += (short) c;
            nonEmpty += (short) c;
            if (state.isRandomlyTicking()) {
                tickingBlock += (short) c;
                ShortArrayList coords = entry.coords;
                short[] raw = coords.elements();
                list.setMinCapacity(Math.min((raw.length + list.size()) * 3 / 2, 4096));
                for (int k = 0; k < c; k++) list.add(raw[k]);
            }
            FluidState fs = state.getFluidState();
            if (!fs.isEmpty()) {
                fluid += (short) c;
                if (fs.isRandomlyTicking()) tickingFluid += (short) c;
            }
        }
        short[] arr = new short[list.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = list.getRaw(i);
        return new Counts(nonEmpty, fluid, tickingBlock, tickingFluid, special, arr);
    }

    private static void verifyOneSection(String label, SimpleBitStorage storage, Palette<BlockState> palette) {
        Counts ref = moonriseRef(storage, palette);
        ShortList list = new ShortList();
        BlockCounting.Scratch s = BlockCounting.recalcMixed(storage, palette, list);
        check(s != null, label + ": recalcMixed returned null");
        check(s.nonEmpty == ref.nonEmpty && s.fluid == ref.fluid
                && s.tickingBlock == ref.tickingBlock && s.tickingFluid == ref.tickingFluid
                && s.specialColliding == ref.special,
            label + ": counter mismatch got=(" + s.nonEmpty + "," + s.fluid + "," + s.tickingBlock + ","
                + s.tickingFluid + "," + s.specialColliding + ") ref=(" + ref.nonEmpty + "," + ref.fluid + ","
                + ref.tickingBlock + "," + ref.tickingFluid + "," + ref.special + ")");
        check(list.size() == ref.coords.length,
            label + ": tickingBlocks len " + list.size() + " != " + ref.coords.length);
        for (int i = 0; i < ref.coords.length; i++) {
            check(list.getRaw(i) == ref.coords[i],
                label + ": tickingBlocks[" + i + "] got=" + list.getRaw(i) + " ref=" + ref.coords[i]);
        }
    }

    private static void verifyNativeLibOnWords(String label, NativeLibrary lib, long[] words, int rtMask) {
        int[] expCounts = new int[16];
        short[] expCoords = new short[4096];
        int expRt = 0;
        for (int wi = 0; wi < 256; wi++) {
            long w = words[wi];
            for (int j = 0; j < 16; j++) {
                int id = (int) ((w >>> (j * 4)) & 15);
                expCounts[id]++;
                if (((rtMask >>> id) & 1) != 0) {
                    expCoords[expRt++] = (short) ((id << 12) | (wi * 16 + j));
                }
            }
        }
        int[] gotCounts = new int[16];
        short[] gotCoords = new short[4096];
        int gotRt = lib.count4(words, rtMask, gotCounts, gotCoords);
        check(gotRt == expRt, label + ": rtCount " + gotRt + " != " + expRt);
        check(Arrays.equals(gotCounts, expCounts), label + ": counts mismatch");
        if (expRt > 0) {
            check(Arrays.mismatch(gotCoords, 0, expRt, expCoords, 0, expRt) < 0, label + ": rtCoords mismatch");
        }
    }

    private static PalettedContainer<BlockState> makeContainer(List<BlockState> entries, int bits, long[] words) {
        var cfg = PalettedContainer.armora$configForPaletteSize(blockStrategy, entries.size());
        check(cfg.bitsInMemory() == bits, "expected bits=" + bits + " got=" + cfg.bitsInMemory());
        Palette<BlockState> pal = cfg.createPalette(blockStrategy, entries);
        BitStorage st = new SimpleBitStorage(bits, 4096, words.clone());
        return PalettedContainer.armora$createDirect(blockStrategy, cfg, st, pal, entries, air);
    }

    private static byte[] inflateBytes(byte[] comp) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, comp.length * 8));
        byte[] buf = new byte[8192];
        try (var in = new FastBufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(comp)))) {
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static List<LevelChunkSection> load4BitSections(Path mcaPath) throws Exception {
        byte[] file = Files.readAllBytes(mcaPath);
        Codec<PalettedContainer<BlockState>> blockCodec = PalettedContainer.codecRW(BlockState.CODEC, blockStrategy, air, null);
        PalettedContainer<Holder<Biome>> dummyBiomes = new PalettedContainer<>(dummyBiome, biomeStrategy, null);
        List<LevelChunkSection> out = new ArrayList<>(7000);
        for (int i = 0; i < 1024; i++) {
            int off = ((file[i * 4] & 0xFF) << 16) | ((file[i * 4 + 1] & 0xFF) << 8) | (file[i * 4 + 2] & 0xFF);
            if (off == 0) continue;
            int pos = off * 4096;
            int len = ByteBuffer.wrap(file, pos, 4).getInt();
            byte[] comp = Arrays.copyOfRange(file, pos + 5, pos + 4 + len);
            byte[] raw = inflateBytes(comp);
            CompoundTag root = FastNBTParser.nbtIoReadStream(new ByteArrayInputStream(raw), NbtAccounter.unlimitedHeap());
            ListTag sections = root.getListOrEmpty("sections");
            for (int j = 0; j < sections.size(); j++) {
                CompoundTag sec = sections.getCompound(j).orElse(null);
                if (sec == null) continue;
                CompoundTag bs = sec.getCompound("block_states").orElse(null);
                if (bs == null) continue;
                PalettedContainer<BlockState> blocks = blockCodec.parse(NbtOps.INSTANCE, bs).getOrThrow();
                if (blocks.data.storage() instanceof SimpleBitStorage sbs && sbs.getBits() == 4) {
                    out.add(new LevelChunkSection(blocks, dummyBiomes));
                }
            }
        }
        return out;
    }

    private static void verifyPoolExhaustion(NativeLibrary lib) throws Exception {
        Field poolField = NativeLibrary.class.getDeclaredField("pool");
        poolField.setAccessible(true);
        NativeBufferPool pool = (NativeBufferPool) poolField.get(lib);
        NativeBufferPool.Buffers[] held = new NativeBufferPool.Buffers[NativeBufferPool.LIMIT];
        for (int i = 0; i < held.length; i++) {
            held[i] = pool.borrow();
            check(held[i] != null, "pool exhausted early at " + i);
        }
        try {
            int[] counts = new int[16];
            short[] coords = new short[4096];
            check(lib.count4(new long[256], 0, counts, coords) == -1, "expected -1 when pool exhausted");
        } finally {
            for (NativeBufferPool.Buffers b : held) pool.release(b);
        }
        int[] counts = new int[16];
        short[] coords = new short[4096];
        check(lib.count4(new long[256], 0, counts, coords) == 0, "expected recovery after pool release");
    }

    private static void verifyEngineAndShadow(Path libPath, String kernel) {
        NativeEngine off = new NativeEngine();
        int[] counts = new int[16];
        short[] coords = new short[4096];
        check(off.count4(new long[256], 0, counts, coords) == -1, "OFF engine must return -1");

        // Clean SHADOW check
        NativeEngine shadow = new NativeEngine();
        shadow.start(NativeEngine.Mode.SHADOW, libPath, kernel, 1);
        long[] words = new long[256];
        for (int i = 0; i < 128; i++) words[i] = 0x1111111111111111L * (i & 15);
        for (int i = 128; i < 256; i++) words[i] = 0xFEDCBA9876543210L;
        int rtMask = (1 << 3) | (1 << 12);
        int rt = 0;
        for (int wi = 0; wi < 256; wi++) {
            long w = words[wi];
            for (int j = 0; j < 16; j++) {
                int id = (int) ((w >>> (j * 4)) & 15);
                counts[id]++;
                if (((rtMask >>> id) & 1) != 0) coords[rt++] = (short) ((id << 12) | (wi * 16 + j));
            }
        }
        check(shadow.count4(words, rtMask, counts, coords) == -2, "SHADOW must return -2");
        shadow.verifyCount4(words, rtMask, counts, coords, rt);
        check(shadow.status().startsWith("mode=SHADOW ") && shadow.status().contains("mismatch=0 ")
            && shadow.blockCountCalls() == 1L, "clean SHADOW failed: " + shadow.status());

        // Injected count mismatch
        NativeEngine badCount = new NativeEngine();
        badCount.start(NativeEngine.Mode.SHADOW, libPath, kernel, 1);
        int[] badCounts = counts.clone();
        badCounts[0] ^= 1;
        int saved0 = badCounts[0];
        badCount.verifyCount4(words, rtMask, badCounts, coords, rt);
        check(badCount.status().startsWith("mode=OFF ") && badCount.status().contains("mismatch=1 ")
            && badCounts[0] == saved0, "count mismatch check failed: " + badCount.status());

        // Injected coord mismatch
        NativeEngine badCoord = new NativeEngine();
        badCoord.start(NativeEngine.Mode.SHADOW, libPath, kernel, 1);
        short[] badCoords = coords.clone();
        badCoords[0] ^= 1;
        short savedC = badCoords[0];
        badCoord.verifyCount4(words, rtMask, counts, badCoords, rt);
        check(badCoord.status().startsWith("mode=OFF ") && badCoord.status().contains("mismatch=1 ")
            && badCoords[0] == savedC, "coord mismatch check failed: " + badCoord.status());
    }

    private static void runVerify(Path libPath, Path mcaPath) throws Exception {
        boolean isArm64 = "aarch64".equals(System.getProperty("os.arch"));
        List<String> kernels = isArm64 ? List.of("scalar", "neon") : List.of("scalar");
        int syntheticCases = 0;

        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState kelp = Blocks.KELP.defaultBlockState();
        BlockState vine = Blocks.VINE.defaultBlockState();
        BlockState lava = Blocks.LAVA.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState fence = Blocks.OAK_FENCE.defaultBlockState();

        List<BlockState> pal4 = List.of(air, stone, grass, kelp, vine, lava, water, fence);
        long[] allAir = new long[256];
        long[] allStone = new long[256]; Arrays.fill(allStone, 0x1111111111111111L);
        long[] allGrass = new long[256]; Arrays.fill(allGrass, 0x2222222222222222L);
        long[] singleNu = new long[256]; singleNu[17] = 0x7654321001234567L;
        long[] oddNu = new long[256]; Arrays.fill(oddNu, 0x7654321076543210L); oddNu[0] = 0L;
        long[] u8Edge = new long[256]; Arrays.fill(u8Edge, 0x0000000000000001L);
        long[] rtLast = new long[256]; rtLast[255] = 2L << 60;
        long[] multiRt = new long[256];
        // Introduce vine(4) before kelp(3) before grass(2), plus lava(5), water(6), fence(7).
        for (int i = 0; i < 256; i++) {
            multiRt[i] = switch (i & 7) {
                case 0 -> 0x0000000000004000L;
                case 1 -> 0x0000000003000000L;
                case 2 -> 0x0000200000000000L;
                case 3 -> 0x5555555555555555L;
                case 4 -> 0x6666666666666666L;
                case 5 -> 0x7777111144443333L;
                case 6 -> 0x2222222222222222L;
                default -> 0x1111111111111111L;
            };
        }

        // Unused RT tail entry (index 2=grass never appears in allStone)
        List<BlockState> palWithUnusedRt = List.of(air, stone, grass);
        // 5-bit (17 entries) and 6-bit (33 entries) multi-RT
        List<BlockState> pal5 = new ArrayList<>();
        pal5.add(air); pal5.add(stone); pal5.add(grass); pal5.add(kelp); pal5.add(vine); pal5.add(lava);
        while (pal5.size() < 18) pal5.add(Blocks.COBBLESTONE.defaultBlockState());
        pal5.set(17, grass);
        long[] words5 = new long[342];
        for (int i = 0; i < words5.length; i++) {
            long w = 0;
            for (int j = 0; j < 12 && i * 12 + j < 4096; j++) {
                int v = (i * 12 + j) % 18;
                if (j == 0 && i == 0) v = 17;
                w |= ((long) v) << (j * 5);
            }
            words5[i] = w;
        }
        List<BlockState> pal6 = new ArrayList<>(pal5);
        while (pal6.size() < 34) pal6.add(Blocks.GRANITE.defaultBlockState());
        pal6.set(33, vine);
        long[] words6 = new long[410];
        for (int i = 0; i < words6.length; i++) {
            long w = 0;
            for (int j = 0; j < 10 && i * 10 + j < 4096; j++) {
                int v = (i * 10 + j) % 34;
                if (j == 1 && i == 0) v = 33;
                w |= ((long) v) << (j * 6);
            }
            words6[i] = w;
        }

        List<LevelChunkSection> mcaSections = mcaPath != null ? load4BitSections(mcaPath) : List.of();
        if (mcaPath != null) check(!mcaSections.isEmpty(), "No 4-bit sections found in " + mcaPath);

        for (String kernel : kernels) {
            NativeEngine.INSTANCE.start(NativeEngine.Mode.NATIVE, libPath, kernel, 1);
            // Reset singleton for next kernel check only via NativeLibrary directly; verify engine for first kernel
            NativeLibrary lib = new NativeLibrary(libPath, kernel);
            check(lib.hasBlockCount(), "missing mc_count_palette4 for " + kernel);

            Object[][] cases = {
                {"allAir", allAir}, {"allStone", allStone}, {"allGrass", allGrass},
                {"singleNu", singleNu}, {"oddNu", oddNu}, {"u8Edge", u8Edge},
                {"rtLast", rtLast}, {"multiRt", multiRt}
            };
            for (Object[] tc : cases) {
                String name = kernel + ":" + tc[0];
                long[] words = (long[]) tc[1];
                verifyNativeLibOnWords(name + ":rt0", lib, words, 0);
                verifyNativeLibOnWords(name + ":rtMulti", lib, words, (1 << 2) | (1 << 3) | (1 << 4));
                var c = makeContainer(pal4, 4, words);
                verifyOneSection(name, (SimpleBitStorage) c.data.storage(), c.data.palette());
                syntheticCases++;
            }
            var unusedC = makeContainer(palWithUnusedRt, 4, allStone);
            verifyOneSection(kernel + ":unusedRt", (SimpleBitStorage) unusedC.data.storage(), unusedC.data.palette());
            syntheticCases++;

            var c5 = makeContainer(pal5, 5, words5);
            verifyOneSection(kernel + ":bits5", (SimpleBitStorage) c5.data.storage(), c5.data.palette());
            var c6 = makeContainer(pal6, 6, words6);
            verifyOneSection(kernel + ":bits6", (SimpleBitStorage) c6.data.storage(), c6.data.palette());
            syntheticCases += 2;

            // Stale palette ID must throw MissingPaletteEntryException before mutating tickingBlocks.
            long[] staleWords = new long[256];
            staleWords[10] = 15L << 8;
            var staleC = makeContainer(palWithUnusedRt, 4, staleWords);
            ShortList staleList = new ShortList();
            boolean threw = false;
            try {
                BlockCounting.recalcMixed((SimpleBitStorage) staleC.data.storage(), staleC.data.palette(), staleList);
            } catch (MissingPaletteEntryException expected) {
                threw = true;
            }
            check(threw && staleList.size() == 0, kernel + ": stale palette ID did not throw cleanly");
            syntheticCases++;

            verifyPoolExhaustion(lib);
            verifyEngineAndShadow(libPath, kernel);

            for (int i = 0; i < mcaSections.size(); i++) {
                var states = mcaSections.get(i).getStates();
                SimpleBitStorage sbs = (SimpleBitStorage) states.data.storage();
                Palette<BlockState> pal = states.data.palette();
                int rtMask = 0;
                for (int id = 0; id < Math.min(pal.getSize(), 16); id++) {
                    BlockState st = pal.valueFor(id);
                    if (!st.isAir() && st.isRandomlyTicking()) rtMask |= (1 << id);
                }
                verifyNativeLibOnWords(kernel + ":mca:" + i, lib, sbs.getRaw(), rtMask);
                if (NativeEngine.INSTANCE.status().contains("kernel=" + kernel + " ")) {
                    verifyOneSection(kernel + ":engineMca:" + i, sbs, pal);
                }
            }
        }
        REAL_OUT.println("{\"ok\":true,\"arch\":\"" + System.getProperty("os.arch")
            + "\",\"kernels\":" + kernels.toString().replace(" ", "").replace("scalar", "\"scalar\"").replace("neon", "\"neon\"")
            + ",\"syntheticCases\":" + syntheticCases
            + ",\"mcaSections\":" + mcaSections.size()
            + ",\"shadowVerified\":true}");
        REAL_OUT.flush();
    }

    private static void runBench(Path mcaPath, String mode, String libArg) throws Exception {
        switch (mode) {
            case "moonrise" -> check(!BlockCounting.JAVA_HIST && !BlockCounting.NATIVE, "moonrise requires both flags false");
            case "javahist" -> check(BlockCounting.JAVA_HIST && !BlockCounting.NATIVE, "javahist requires javaBlockCount=true only");
            case "scalar", "neon" -> {
                check(BlockCounting.NATIVE, mode + " requires nativeBlockCount=true");
                NativeEngine.INSTANCE.start(NativeEngine.Mode.NATIVE, Path.of(libArg), mode, 1);
                check(NativeEngine.INSTANCE.status().startsWith("mode=NATIVE "), "engine failed: " + NativeEngine.INSTANCE.status());
            }
            default -> throw new IllegalArgumentException("Unknown mode: " + mode);
        }
        ThreadMXBean mx = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        check(mx.isThreadAllocatedMemorySupported(), "thread alloc unsupported");
        mx.setThreadAllocatedMemoryEnabled(true);

        List<LevelChunkSection> sections = load4BitSections(mcaPath);
        int n = sections.size();
        check(n > 0, "no 4-bit sections");
        long callsBefore = NativeEngine.INSTANCE.blockCountCalls();

        for (int w = 0; w < WARMUP; w++) {
            for (int i = 0; i < n; i++) {
                LevelChunkSection s = sections.get(i);
                s.recalcBlockCounts();
                SINK += fNonEmpty.getShort(s);
            }
        }
        long[] passNs = new long[PASSES];
        long[] passAlloc = new long[PASSES];
        for (int p = 0; p < PASSES; p++) {
            long a0 = mx.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            for (int i = 0; i < n; i++) {
                LevelChunkSection s = sections.get(i);
                s.recalcBlockCounts();
                SINK += s.hasOnlyAir() ? 0 : 1;
            }
            passNs[p] = System.nanoTime() - t0;
            passAlloc[p] = mx.getCurrentThreadAllocatedBytes() - a0;
        }
        long benchCalls = NativeEngine.INSTANCE.blockCountCalls() - callsBefore;
        if (mode.equals("scalar") || mode.equals("neon")) {
            long expected = (long) (WARMUP + PASSES) * n;
            check(benchCalls == expected,
                "blockCountCalls=" + benchCalls + " expected=" + expected);
            check(NativeEngine.INSTANCE.status().contains("fallback=0 mismatch=0 "),
                "unexpected fallback/mismatch: " + NativeEngine.INSTANCE.status());
        }
        long[] sortedNs = passNs.clone();
        long[] sortedAlloc = passAlloc.clone();
        Arrays.sort(sortedNs);
        Arrays.sort(sortedAlloc);
        double medianMs = sortedNs[PASSES / 2] / 1e6;
        double meanMs = 0;
        for (long v : passNs) meanMs += v;
        meanMs = (meanMs / PASSES) / 1e6;
        double usPerSec = (medianMs * 1000.0) / n;
        double nsPerVoxel = (medianMs * 1e6) / (n * 4096.0);
        REAL_OUT.println(String.format(Locale.ROOT,
            "{\"mode\":\"%s\",\"sections\":%d,\"warmup\":%d,\"passes\":%d,\"medianMs\":%.3f,\"meanMs\":%.3f,\"usPerSection\":%.3f,\"nsPerVoxel\":%.3f,\"medianAllocBytes\":%d,\"passNs\":%s,\"passAlloc\":%s,\"blockCountCalls\":%d,\"sink\":%d}",
            mode, n, WARMUP, PASSES, medianMs, meanMs, usPerSec, nsPerVoxel, sortedAlloc[PASSES / 2],
            Arrays.toString(passNs).replace(" ", ""), Arrays.toString(passAlloc).replace(" ", ""),
            benchCalls, SINK));
        REAL_OUT.flush();
    }

    private static final java.io.PrintStream REAL_OUT = System.out;

    public static void main(String[] args) throws Exception {
        initMinecraft();
        if (args.length >= 2 && args[0].equals("--verify")) {
            runVerify(Path.of(args[1]), args.length >= 3 ? Path.of(args[2]) : null);
        } else if (args.length >= 3 && args[0].equals("--bench")) {
            runBench(Path.of(args[1]), args[2], args.length >= 4 ? args[3] : "");
        } else {
            throw new IllegalArgumentException("Usage: --verify <lib> [mca] | --bench <mca> <mode> [lib]");
        }
    }
}
