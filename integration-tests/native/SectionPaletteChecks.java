package org.mcserver.acceleration;

import com.mojang.serialization.Codec;
import net.minecraft.core.IdMapper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** Standalone check against the server's real container and NBT codecs. */
public final class SectionPaletteChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void shared(Strategy<String> strategy) throws Exception {
        var slot = new SectionPalettes.Batch().blocks;
        var string = PalettedContainer.codecRW(Codec.STRING, strategy, "a", null);
        var named = PalettedContainer.codecRW(Codec.STRING.fieldOf("Name").codec(), strategy, "a", null);
        var source = new PalettedContainer<>("a", strategy, null);
        var expected = string.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
        long initial = SectionPalettes.sharedHits();
        for (int i = 0; i < 3; i++) {
            var target = new CompoundTag();
            new SectionPalettes.Writer<>(string, slot).store(target, "s", source);
            check(expected.equals(target.get("s")));
            target.getCompoundOrEmpty("s").getListOrEmpty("palette").clear();
        }
        check(SectionPalettes.sharedHits() == initial + 2);
        var namedTarget = new CompoundTag();
        var namedExpected = named.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
        new SectionPalettes.Writer<>(named, slot).store(namedTarget, "s", source);
        check(namedExpected.equals(namedTarget.get("s")));
        check(!expected.equals(namedTarget.get("s")));
        check(SectionPalettes.sharedHits() == initial + 2);
        // A different codec must miss even on the same value. Mutating returned NBT
        // must never affect a subsequent chunk, including under competing updates.
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 4; i++) {
                var codec = i < 2 ? named : string;
                var value = new PalettedContainer<>((i & 1) == 0 ? "a" : "b", strategy, null);
                var reference = codec.encodeStart(NbtOps.INSTANCE, value).getOrThrow();
                tasks.add(pool.submit(() -> {
                    for (int n = 0; n < 200; n++) {
                        var writer = new SectionPalettes.Writer<>(codec, slot);
                        var target = new CompoundTag();
                        for (int hit = 0; hit < 2; hit++) {
                            writer.store(target, "s", value);
                            check(reference.equals(target.get("s")));
                            var palette = target.getCompoundOrEmpty("s").getListOrEmpty("palette");
                            palette.getCompoundOrEmpty(0).putString("Name", "changed");
                            palette.clear();
                        }
                    }
                }));
            }
            for (var task : tasks) task.get();
        }
        source.getAndSet(1, 1, 1, "b");
        var target = new CompoundTag();
        new SectionPalettes.Writer<>(string, slot).store(target, "s", source);
        check(target.get("s").equals(string.encodeStart(NbtOps.INSTANCE, source).getOrThrow()));
    }

    private static void exercise(Strategy<String> strategy, Codec<String> entries) {
        var codec = PalettedContainer.codecRW(entries, strategy, "a", null);
        var reader = new SectionPalettes.Reader<>(codec);
        var writer = new SectionPalettes.Writer<>(codec);
        var source = new PalettedContainer<>("a", strategy, null);
        var expected = (CompoundTag) codec.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
        var first = new CompoundTag();
        writer.store(first, "s", source);
        var a = reader.parse(first.getCompoundOrEmpty("s")).getOrThrow();
        a.getAndSet(0, 0, 0, "b");
        first.getCompoundOrEmpty("s").getListOrEmpty("palette").clear();
        var second = new CompoundTag();
        writer.store(second, "s", source);
        check(second.getCompoundOrEmpty("s").equals(expected));
        var b = reader.parse(second.getCompoundOrEmpty("s")).getOrThrow();
        check(a != b && b.get(0, 0, 0).equals("a"));
        var third = new CompoundTag();
        writer.store(third, "s", source);
        // The template may share a StringTag, never a mutable list, compound or map.
        var entry = second.getCompoundOrEmpty("s").getListOrEmpty("palette").get(0);
        if (entry instanceof CompoundTag state) state.putString("Name", "changed");
        second.getCompoundOrEmpty("s").getListOrEmpty("palette").clear();
        second.getCompoundOrEmpty("s").putString("unexpected", "changed");
        check(third.getCompoundOrEmpty("s").equals(expected));
        var before = SectionPalettes.counters();
        var extra = expected.copy();
        extra.putInt("other", 1);
        reader.parse(extra).getOrThrow();
        check(!reader.parse(new CompoundTag()).isSuccess());
        source.getAndSet(1, 1, 1, "b");
        writer.store(third, "s", source);
        var mixed = third.getCompoundOrEmpty("s");
        check(mixed.equals(codec.encodeStart(NbtOps.INSTANCE, source).getOrThrow()));
        check(reader.parse(mixed).getOrThrow().get(1, 1, 1).equals("b"));
        check(java.util.Arrays.equals(before, SectionPalettes.counters()));
    }

    public static void main(String[] args) throws Exception {
        for (int mask = 0; mask < 8; ++mask) {
            check((SectionPalettes.newBatch((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0) != null)
                == (mask == 1 && Boolean.getBoolean("armoramc.shareFlushPalettes")));
            check(SectionPalettes.forLiveFlush((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0)
                == (mask == 1 && Boolean.getBoolean("armoramc.flushSectionNbt")));
        }
        var ids = new IdMapper<String>();
        ids.add("a");
        ids.add("b");
        exercise(Strategy.createForBiomes(ids), Codec.STRING);
        exercise(Strategy.createForBlockStates(ids), Codec.STRING.fieldOf("Name").codec());
        check(java.util.Arrays.equals(SectionPalettes.counters(), new long[]{2, 4}));
        shared(Strategy.createForBlockStates(ids));
        System.out.println("PASS singleton codec equality, isolated edits and mixed fallback");
    }
}
