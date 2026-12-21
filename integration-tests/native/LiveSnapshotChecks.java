package net.minecraft.world.level.chunk.storage;

import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** Run against patched server classes, with no server or world required. */
public final class LiveSnapshotChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        var log = System.out;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var ticking = LevelChunkSection.class.getDeclaredField("tickingBlocks");
        ticking.setAccessible(true);
        var deferred = LevelChunkSection.class.getDeclaredField("armora$deferredTicks");
        deferred.setAccessible(true);
        var offsets = new ShortArrayList(new short[] {0, 4095, -1});
        var source = new ShortList[] {null, new ShortArrayList(), offsets};
        var copied = SerializableChunkData.armora$copyOffsets(source);
        check(copied.length == 3 && copied[0] == null && copied[1] == null && copied[2].equals(offsets));
        offsets.clear();
        check(copied[2].size() == 3);

        var ids = new IdMapper<Holder<Biome>>();
        Holder<Biome> first = Holder.direct(null), second = Holder.direct(null);
        ids.add(first);
        ids.add(second);
        var air = Blocks.AIR.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        for (boolean mixed : new boolean[] {false, true}) {
            var blocks = new PalettedContainer<>(air, Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), null);
            var biomes = new PalettedContainer<>(first, Strategy.createForBiomes(ids), null);
            var live = new LevelChunkSection(blocks, biomes);
            if (mixed) live.setBlockState(0, 0, 0, stone, true);
            var snapshot = live.armora$snapshot();
            var original = live.copy();
            check(ticking.get(live) != null && ticking.get(original) != null);
            check(ticking.get(snapshot) == null && deferred.get(snapshot) == null);
            live.setBlockState(1, 0, 0, grass, true);
            biomes.getAndSet(0, 0, 0, second);
            check(snapshot.getBiomes().get(0, 0, 0) == first);
            check(snapshot.getBlockState(1, 0, 0) == air);
            check(snapshot.getBlockState(0, 0, 0) == (mixed ? stone : air));
            check(deferred.get(snapshot) == null);
            snapshot.setBlockState(2, 0, 0, grass, true);
            check(snapshot.moonrise$getTickingBlockList() != live.moonrise$getTickingBlockList());
            check(deferred.get(snapshot) == snapshot.moonrise$getTickingBlockList());
            check(snapshot.moonrise$getTickingBlockList().size() == 1);
            check(original.getBlockState(2, 0, 0) == air && live.getBlockState(2, 0, 0) == air);
            snapshot.recalcBlockCounts();
            check(snapshot.moonrise$getTickingBlockList().size() == 1);
        }
        log.println("PASS live section, tick list, biome and offset snapshot isolation");
    }
}
