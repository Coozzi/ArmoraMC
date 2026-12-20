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
        second.getCompoundOrEmpty("s").getListOrEmpty("palette").clear();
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

    public static void main(String[] args) {
        for (int mask = 0; mask < 8; ++mask) {
            check(SectionPalettes.forLiveFlush((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0)
                == (mask == 1 && Boolean.getBoolean("armoramc.flushSectionNbt")));
        }
        var ids = new IdMapper<String>();
        ids.add("a");
        ids.add("b");
        exercise(Strategy.createForBiomes(ids), Codec.STRING);
        exercise(Strategy.createForBlockStates(ids), Codec.STRING.fieldOf("Name").codec());
        check(java.util.Arrays.equals(SectionPalettes.counters(), new long[]{2, 4}));
        System.out.println("PASS singleton codec equality, isolated edits and mixed fallback");
    }
}
