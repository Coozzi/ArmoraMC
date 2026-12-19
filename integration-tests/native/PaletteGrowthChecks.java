package org.mcserver.acceleration;

import com.sun.management.ThreadMXBean;
import java.io.DataOutputStream;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.minecraft.core.IdMapper;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.MissingPaletteEntryException;
import net.minecraft.world.level.chunk.PaletteResize;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** Replays the edit triggering onResize. Construction and verification are outside measured batches. */
public final class PaletteGrowthChecks {
    private static final Object[] STATES = new Object[512];
    private static final Strategy<Object> STRATEGY;
    static {
        var ids = new IdMapper<Object>();
        for (int i = 0; i < STATES.length; ++i) {
            STATES[i] = new String("same"); // equal but distinct identities
            ids.add(STATES[i]);
        }
        STRATEGY = Strategy.createForBlockStates(ids);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static PalettedContainer<Object> section(long[] words, int count, boolean duplicate) {
        var cfg = PalettedContainer.armora$configForPaletteSize(STRATEGY, count);
        Object[] entries = Arrays.copyOf(STATES, count);
        if (duplicate) entries[15] = entries[2];
        List<Object> values = Arrays.asList(entries);
        return PalettedContainer.armora$createDirect(STRATEGY, cfg, new SimpleBitStorage(4, 4096, words),
            cfg.createPalette(STRATEGY, values), values, STATES[0]);
    }

    private static void roundTrip(PalettedContainer<Object> value) {
        var decoded = PalettedContainer.unpack(STRATEGY, value.pack(STRATEGY), STATES[0], null).getOrThrow();
        for (int i = 0; i < 4096; ++i) check(decoded.get(i) == value.get(i), "round trip");
    }

    private static void verify(long[] words, boolean duplicate, boolean reload) {
        var blocks = section(words.clone(), 16, duplicate);
        var old = blocks.data;
        var cfg = PalettedContainer.armora$configForPaletteSize(STRATEGY, 17);
        var expected = new PalettedContainer.Data<>(cfg, new SimpleBitStorage(5, 4096),
            cfg.createPalette(STRATEGY, List.of()));
        expected.copyFrom(old.palette(), old.storage());
        Object before = blocks.get(4095);
        expected.storage().set(4095, expected.palette().idFor(STATES[16], PaletteResize.noResizeExpected()));
        long calls = NativeEngine.INSTANCE.growthCalls();
        check(blocks.getAndSet(15, 15, 15, STATES[16]) == before, "previous block");
        if (duplicate) check(calls == NativeEngine.INSTANCE.growthCalls(), "duplicate entered Zig");
        check(old != blocks.data && Arrays.equals(old.storage().getRaw(), words), "old snapshot");
        check(Arrays.equals(expected.storage().getRaw(), blocks.data.storage().getRaw()), "packed words");
        check(blocks.data.palette().getSize() == expected.palette().getSize(), "palette size");
        for (int i = 0; i < expected.palette().getSize(); ++i)
            check(blocks.data.palette().valueFor(i) == expected.palette().valueFor(i), "palette order");
        if (reload) roundTrip(blocks);
    }

    private static void exhaustedPool() throws Exception {
        var engine = NativeEngine.INSTANCE;
        var libraryField = NativeEngine.class.getDeclaredField("library");
        var poolField = NativeLibrary.class.getDeclaredField("pool");
        libraryField.setAccessible(true);
        poolField.setAccessible(true);
        var pool = (NativeBufferPool) poolField.get(libraryField.get(engine));
        var held = new ArrayList<NativeBufferPool.Buffers>();
        try {
            for (int i = 0; i < NativeBufferPool.LIMIT; ++i) {
                var slot = pool.borrow();
                check(slot != null, "leaked slot");
                held.add(slot);
            }
            long calls = engine.growthCalls();
            verify(new long[256], false, false);
            check(calls == engine.growthCalls() && engine.status().contains("fallback=1 "), "pool exhaustion");
        } finally {
            held.forEach(pool::release);
        }
    }

    private static void boundaries() {
        long[] words = new long[256];
        Arrays.fill(words, 0xfedcba9876543210L);
        var blocks = section(words.clone(), 16, false);
        roundTrip(blocks);
        for (int i = 16; i < 32; ++i) blocks.set(i, STATES[i]);
        roundTrip(blocks);
        long eligible = PaletteGrowth.eligibleCalls();
        blocks.set(32, STATES[32]);
        check(blocks.data.storage().getBits() == 6, "5 to 6");
        roundTrip(blocks);
        var preset = new PalettedContainer<>(STATES[0], STRATEGY, new Object[] { STATES[1] });
        for (int i = 1; i <= 32; ++i) preset.set(i, STATES[i]);
        for (int i = 0; i <= 32; ++i) check(preset.get(i) == STATES[i], "preset");
        try {
            section(words.clone(), 15, false).onResize(5, STATES[16]);
            throw new AssertionError("invalid ID accepted");
        } catch (MissingPaletteEntryException expected) {
            // Original error contract.
        }
        check(PaletteGrowth.eligibleCalls() == eligible, "unexpected fast path");
        verify(words, true, true);
        Arrays.fill(words, -1L);
        verify(words, false, true);
        words[255] = 0x0123ffffffffffffL;
        verify(words, false, true);
        Random random = new Random(0x439521);
        for (int i = 0; i < 1000; ++i) {
            Arrays.setAll(words, j -> random.nextLong());
            verify(words, i % 13 == 0, i % 50 == 0);
        }
    }

    private static void extract(Path region, Path output) throws Exception {
        var out = System.out;
        NativeBlockCountChecks.initMinecraft();
        var sections = NativeBlockCountChecks.load4BitSections(region);
        int full = 0;
        try (var file = new DataOutputStream(Files.newOutputStream(output))) {
            for (var section : sections) {
                var data = section.getStates().data;
                if (data.palette().getSize() != 16) continue;
                ++full;
                for (long word : data.storage().getRaw()) file.writeLong(word);
            }
        }
        out.println("fourBit=" + sections.size() + " full=" + full);
        check(full > 0, "empty corpus");
    }

    private static void measure(String mode, List<long[]> corpus, boolean nativeExpected) {
        var mx = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        mx.setThreadAllocatedMemoryEnabled(true);
        mx.setThreadCpuTimeEnabled(true);
        int batch = 64, warmup = 128, passes = 256;
        var edits = new ArrayList<PalettedContainer<Object>>(batch);
        long[] times = new long[passes];
        long allocated = 0, cpu = 0, checksum = 0;
        long startCalls = NativeEngine.INSTANCE.growthCalls();
        long startEligible = PaletteGrowth.eligibleCalls();
        for (int p = -warmup; p < passes; ++p) {
            edits.clear();
            for (int j = 0; j < batch; ++j)
                edits.add(section(corpus.get(((p + warmup) * batch + j) % corpus.size()), 16, false));
            long bytes = mx.getCurrentThreadAllocatedBytes(), c = mx.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            for (int j = 0; j < batch; ++j) edits.get(j).getAndSet(15, 15, 15, STATES[16]);
            long elapsed = System.nanoTime() - start;
            if (p >= 0) {
                times[p] = elapsed;
                cpu += mx.getCurrentThreadCpuTime() - c;
                allocated += mx.getCurrentThreadAllocatedBytes() - bytes;
            }
            for (var edit : edits) checksum = checksum * 31 + Arrays.hashCode(edit.data.storage().getRaw());
        }
        long calls = NativeEngine.INSTANCE.growthCalls() - startCalls;
        long total = (long) batch * (passes + warmup);
        check(calls == (nativeExpected ? total : 0), NativeEngine.INSTANCE.status());
        if (Boolean.getBoolean("armoramc.trackPaletteGrowth"))
            check(PaletteGrowth.eligibleCalls() - startEligible == total, "eligibility");
        check(NativeEngine.INSTANCE.status().contains("mismatch=0 "), "shadow mismatch");
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,
            "{\"mode\":\"%s\",\"patterns\":%d,\"batch\":%d,\"passes\":%d,\"medianNsPerEdit\":%.1f,"
            + "\"batchP99Ns\":%d,\"maxNs\":%d,\"cpuNsPerEdit\":%.1f,\"bytesPerEdit\":%.1f,"
            + "\"callsIncludingWarmup\":%d,\"checksum\":%d}%n",
            mode, corpus.size(), batch, passes, times[passes / 2] / (double) batch,
            times[(int) Math.ceil(passes * .99) - 1], times[passes - 1], cpu / (double) (passes * batch),
            allocated / (double) (passes * batch), calls, checksum);
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("extract")) {
            extract(Path.of(args[1]), Path.of(args[2]));
            return;
        }
        String mode = args[0];
        boolean nativeExpected = switch (mode) {
            case "base", "java", "fallback" -> false;
            case "scalar", "neon", "auto", "shadow" -> true;
            default -> throw new IllegalArgumentException(mode);
        };
        boolean fallback = mode.equals("fallback");
        System.setProperty("armoramc.javaPaletteGrowth", Boolean.toString(mode.equals("java")));
        System.setProperty("armoramc.nativePaletteGrowth", Boolean.toString(nativeExpected || fallback));
        if (nativeExpected || fallback) NativeEngine.INSTANCE.start(mode.equals("shadow") ? NativeEngine.Mode.SHADOW
            : NativeEngine.Mode.NATIVE, Path.of(args[1]), mode.equals("shadow") || fallback ? "auto" : mode, 1);
        if (fallback) check(NativeEngine.INSTANCE.growthMode() == NativeEngine.Mode.OFF, "expected unavailable growth");
        if (nativeExpected) exhaustedPool();
        boundaries();
        var corpus = new ArrayList<long[]>();
        if (args.length > 2) {
            var bytes = ByteBuffer.wrap(Files.readAllBytes(Path.of(args[2])));
            while (bytes.hasRemaining()) {
                long[] words = new long[256];
                for (int i = 0; i < words.length; ++i) words[i] = bytes.getLong();
                corpus.add(words);
            }
        } else {
            var random = new Random(15);
            for (int i = 0; i < 64; ++i) corpus.add(random.longs(256).toArray());
        }
        check(!corpus.isEmpty(), "no patterns");
        for (long[] words : corpus) verify(words, false, true);
        measure(mode, corpus, nativeExpected);
    }
}
