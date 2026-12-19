package org.mcserver.acceleration;

import java.nio.file.Path;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** One controlled Bukkit-independent edit per decoded four-bit section, entirely in memory. */
public final class PaletteGrowthRegionChecks {
    public static void main(String[] args) throws Exception {
        var out = System.out;
        System.setProperty("armoramc.trackPaletteGrowth", "true");
        System.setProperty("armoramc.nativePaletteGrowth", "true");
        NativeBlockCountChecks.initMinecraft();
        var sections = NativeBlockCountChecks.load4BitSections(Path.of(args[0]));
        var engine = NativeEngine.INSTANCE;
        var mode = NativeEngine.Mode.valueOf(args[2]);
        engine.start(mode, Path.of(args[1]), "auto", 1);
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        var marker = Blocks.DIAMOND_BLOCK.defaultBlockState();
        long initial = PaletteGrowth.eligibleCalls();
        int expected = 0;
        for (var section : sections) {
            var blocks = section.getStates();
            var old = blocks.copy();
            boolean full = old.data.palette().getSize() == 16 && !old.maybeHas(state -> state == marker);
            if (full) ++expected;
            if (section.setBlockState(15, 15, 15, marker) != old.get(4095))
                throw new AssertionError("wrong previous state");
            if (blocks.data.storage().getBits() != (full ? 5 : 4))
                throw new AssertionError("unexpected storage width");
            var decoded = PalettedContainer.unpack(strategy, blocks.pack(strategy),
                Blocks.AIR.defaultBlockState(), null).getOrThrow();
            for (int i = 0; i < 4096; ++i) {
                var want = i == 4095 ? marker : old.get(i);
                if (blocks.get(i) != want || decoded.get(i) != want) throw new AssertionError("block " + i);
            }
        }
        long eligible = PaletteGrowth.eligibleCalls() - initial;
        if (expected == 0 || eligible != expected || engine.growthMode() != mode
            || engine.growthCalls() != (mode == NativeEngine.Mode.OFF ? 0 : expected))
            throw new AssertionError("expected=" + expected + " eligible=" + eligible + " " + engine.status());
        out.println("PASS region mode=" + mode + " edits=" + sections.size()
            + " eligible=" + eligible + " native=" + engine.growthCalls());
    }
}
