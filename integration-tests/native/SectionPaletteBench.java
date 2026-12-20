package org.mcserver.acceleration;

import com.mojang.serialization.Codec;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import net.minecraft.core.IdMapper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** CPU and allocation cost of singleton encoding only. Run in a separate JVM. */
public final class SectionPaletteBench {
    private static volatile CompoundTag[] sink;
    private final PalettedContainer<String> blocks, biomes;
    private final Codec<PalettedContainer<String>> blockCodec, biomeCodec;

    private SectionPaletteBench() {
        var ids = new IdMapper<String>();
        ids.add("minecraft:air");
        ids.add("minecraft:plains");
        var bs = Strategy.createForBlockStates(ids);
        var bio = Strategy.createForBiomes(ids);
        blocks = new PalettedContainer<>("minecraft:air", bs, null);
        biomes = new PalettedContainer<>("minecraft:plains", bio, null);
        blockCodec = PalettedContainer.codecRW(Codec.STRING.fieldOf("Name").codec(), bs, "minecraft:air", null);
        biomeCodec = PalettedContainer.codecRW(Codec.STRING, bio, "minecraft:plains", null);
    }

    private void encode(boolean share) {
        var batch = share ? new SectionPalettes.Batch() : null;
        for (int chunk = 0; chunk < 198; chunk++) {
            var block = new SectionPalettes.Writer<>(blockCodec, share ? batch.blocks : null);
            var biome = new SectionPalettes.Writer<>(biomeCodec, share ? batch.biomes : null);
            CompoundTag[] sections = new CompoundTag[24];
            for (int y = 0; y < sections.length; y++) {
                var tag = sections[y] = new CompoundTag();
                block.store(tag, "block_states", blocks);
                biome.store(tag, "biomes", biomes);
            }
            sink = sections;
        }
    }

    public static void main(String[] args) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadCpuTimeEnabled() || !bean.isThreadAllocatedMemoryEnabled())
            throw new IllegalStateException("Requires thread CPU and allocation counters");
        var bench = new SectionPaletteBench();
        bench.encode(false);
        var expected = sink;
        bench.encode(true);
        if (!Arrays.equals(expected, sink)) throw new AssertionError("Mismatched singleton encoding");
        for (int round = 0; round < 60; round++) {
            for (int position = 0; position < 2; position++) {
                boolean share = (round + position) % 2 != 0;
                long bytes = bean.getCurrentThreadAllocatedBytes();
                long cpu = bean.getCurrentThreadCpuTime();
                for (int rep = 0; rep < 10; rep++) bench.encode(share);
                cpu = bean.getCurrentThreadCpuTime() - cpu;
                bytes = bean.getCurrentThreadAllocatedBytes() - bytes;
                if (round >= 40) System.out.println(share + " " + cpu / 10 + " " + bytes / 10);
            }
        }
    }
}
