package org.mcserver.test;

import ca.spottedleaf.moonrise.common.list.ShortList;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reads all blocks, biomes and heights of a square of chunks around the origin and prints a number for each. It also compares what
 * every section has counted, such as blocks that tick, with a new section that counts the same blocks from the start.
 */
public final class EditorProbe extends JavaPlugin {
    private static final String[] COUNTS = {"nonEmptyBlockCount", "fluidCount", "tickingBlockCount", "tickingFluidCount", "specialCollidingBlocks"};

    @Override
    @SuppressWarnings("unchecked")
    public boolean onCommand(final CommandSender sender, final Command command, final String label, final String[] args) {
        final int radius = Integer.parseInt(args[0]);
        final ServerLevel level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        final var names = level.registryAccess().lookupOrThrow(Registries.BIOME);
        long blocks = 1, biomes = 1, heights = 1;
        int sections = 0, ticking = 0, wrong = 0;
        String first = "";
        try {
            final Field[] counts = new Field[COUNTS.length];
            for (int i = 0; i < COUNTS.length; i++) {
                counts[i] = LevelChunkSection.class.getDeclaredField(COUNTS[i]);
                counts[i].setAccessible(true);
            }
            for (int z = -radius; z <= radius; z++) for (int x = -radius; x <= radius; x++) {
                final LevelChunk chunk = level.getChunk(x, z);
                for (final LevelChunkSection section : chunk.getSections()) {
                    sections++;
                    for (int at = 0; at < 4096; at++) {
                        final BlockState state = section.getBlockState(at & 15, at >> 8, at >> 4 & 15);
                        blocks = (blocks ^ Block.getId(state)) * 0x9E3779B97F4A7C15L;
                        blocks ^= blocks >>> 29;
                    }
                    for (int at = 0; at < 64; at++) {
                        final Holder<Biome> biome = section.getNoiseBiome(at & 3, at >> 4, at >> 2 & 3);
                        biomes = (biomes ^ names.getId(biome.value())) * 0x9E3779B97F4A7C15L;
                        biomes ^= biomes >>> 29;
                    }
                    final LevelChunkSection again = new LevelChunkSection(section.getStates().copy(), (PalettedContainer<Holder<Biome>>) section.getBiomes());
                    final StringBuilder found = new StringBuilder();
                    for (int i = 0; i < counts.length; i++) {
                        if (counts[i].getShort(section) != counts[i].getShort(again)) {
                            found.append(' ').append(COUNTS[i]).append(' ').append(counts[i].getShort(section)).append(" instead of ").append(counts[i].getShort(again));
                        }
                    }
                    final long[] listed = positions(section.moonrise$getTickingBlockList()), expected = positions(again.moonrise$getTickingBlockList());
                    ticking += expected.length;
                    if (!Arrays.equals(listed, expected)) found.append(" list of ").append(listed.length).append(" ticking blocks instead of ").append(expected.length);
                    if (!found.isEmpty() && wrong++ == 0) first = " first: chunk " + x + " " + z + found;
                }
                for (final Map.Entry<Heightmap.Types, Heightmap> map : chunk.getHeightmaps()) {
                    for (int at = 0; at < 256; at++) {
                        heights = (heights ^ map.getValue().getFirstAvailable(at & 15, at >> 4) + map.getKey().ordinal() * 1024L) * 0x9E3779B97F4A7C15L;
                        heights ^= heights >>> 29;
                    }
                }
            }
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        this.getLogger().info("EDITOR_STATE sections=" + sections + " blocks=" + blocks + " biomes=" + biomes + " heights=" + heights + " ticking=" + ticking + " wrong=" + wrong + first);
        return true;
    }

    private static long[] positions(final ShortList list) {
        final long[] out = new long[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.getRaw(i);
        Arrays.sort(out);
        return out;
    }
}
