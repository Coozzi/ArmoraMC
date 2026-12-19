package org.mcserver.acceleration;

import com.mojang.serialization.Codec;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.nbt.IntTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;

/** Exercises real compiled ChunkAccess + DirtyCraftPersistentDataContainer tryMarkSaved semantics. */
public final class CleanChunkServerChecks {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var height = LevelHeightAccessor.create(-64, 384);
        var blockStrategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        BlockState air = Blocks.AIR.defaultBlockState();
        var biomeIds = new IdMapper<Holder<Biome>>();
        Holder<Biome> dummyBiome = Holder.direct(null);
        biomeIds.add(dummyBiome);
        var biomeStrategy = Strategy.createForBiomes(biomeIds);
        Codec<PalettedContainer<BlockState>> blockCodec = PalettedContainer.codecRW(BlockState.CODEC, blockStrategy, air, null);
        var factory = new PalettedContainerFactory(blockStrategy, air, blockCodec, biomeStrategy, dummyBiome, null, null);

        var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, height, factory, null);
        check(!chunk.isUnsaved(), "fresh chunk should start clean");
        check(!chunk.persistentDataContainer.dirty(), "fresh chunk PDC should be clean");

        // Critical audit case: unsaved == false, pdc.dirty() == true
        chunk.persistentDataContainer.set(new NamespacedKey("armoramc", "only_pdc"), PersistentDataType.STRING, "v");
        check(chunk.persistentDataContainer.dirty(), "PDC set must mark dirty");
        check(chunk.isUnsaved(), "isUnsaved must return true for PDC-only edit");
        check(chunk.tryMarkSaved(), "tryMarkSaved must return true for PDC-only edit");
        check(!chunk.persistentDataContainer.dirty(), "tryMarkSaved must clear PDC dirty flag when unsaved was false");
        check(!chunk.isUnsaved(), "chunk must be clean after tryMarkSaved");
        check(!chunk.tryMarkSaved(), "second tryMarkSaved must return false");

        // unsaved-only clear
        chunk.markUnsaved();
        check(chunk.isUnsaved(), "markUnsaved must mark chunk unsaved");
        check(chunk.tryMarkSaved(), "tryMarkSaved must return true for unsaved-only chunk");
        check(!chunk.isUnsaved(), "unsaved-only chunk must be clean after tryMarkSaved");

        // combined unsaved + pdc dirty clear
        chunk.markUnsaved();
        chunk.persistentDataContainer.put("raw", IntTag.valueOf(1));
        check(chunk.isUnsaved() && chunk.persistentDataContainer.dirty(), "combined flags must be dirty");
        check(chunk.tryMarkSaved(), "tryMarkSaved must return true for combined flags");
        check(!chunk.isUnsaved() && !chunk.persistentDataContainer.dirty(), "combined flags must be clean");

        System.out.println("PASS real ChunkAccess.tryMarkSaved clears PDC-only, unsaved-only and combined dirtiness");
    }
}
