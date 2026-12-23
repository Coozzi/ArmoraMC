package org.mcserver.acceleration;

import ca.spottedleaf.moonrise.common.util.TickThread;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSpawnOverride;
import org.bukkit.craftbukkit.generator.CustomChunkGenerator;
import org.jspecify.annotations.Nullable;

/**
 * Natural spawning tries every mob category in every chunk near a player, each tick. Many of these attempts are for a
 * category without a mob in any biome or structure around, such as axolotls outside lush caves: they look for a player, a
 * biome and a list of mobs, and the list is empty. Such a category never reaches its limit, so the attempts never stop.
 *
 * <p>Every chunk knows the categories that its own biomes and structures have mobs for, and those of all chunks up to two
 * chunks away, because an attempt walks up to 20 blocks before it picks a mob. The other categories are skipped. A skipped
 * attempt could not have reached a mob, an event or the world. Only the random numbers of later attempts differ.
 *
 * <p>Monsters are never skipped, because nether bricks bring the mobs of a fortress with them. Nothing is skipped in a world
 * whose generator or environment attributes choose the mobs in their own way.
 *
 * <p>A biome that is set through a chunk counts at once. Every chunk near a player is read again after 512 ticks, for plugins
 * that write into its sections. A change to the mob list of a biome takes up to 256 ticks more.
 *
 * <p>{@code -Darmoramc.disableEmptySpawnSkipping=true} turns this off. One instance per world, for the server thread only.
 */
public final class EmptySpawns {
    public static final boolean ENABLED = !Boolean.getBoolean("armoramc.disableEmptySpawnSkipping");
    /** Test only: run the attempts that would be skipped, and count the mob lists that are not empty. */
    public static final boolean VERIFY = ENABLED && SpawnLookups.VERIFY;
    /** Test only: whether the current attempt would be skipped. */
    public static boolean skipped;

    private static final int CHUNKS_AROUND = 2;
    /** One less than the ticks between two readings of a chunk, a power of two. */
    private static final int READ_AGAIN = 511;
    /** What a chunk may have before it is read, or when nothing is skipped in its world. */
    public static final int EVERYTHING = -1;

    private final ServerLevel level;
    private final Reference2IntOpenHashMap<Biome> categoriesOfBiomes = new Reference2IntOpenHashMap<>();
    private long period = Long.MIN_VALUE;
    private boolean usable;
    private int found;

    public EmptySpawns(final ServerLevel level) {
        this.level = level;
    }

    /** Called every tick for every chunk near a player, whether anything may spawn in this tick or not. */
    public void tick(final LevelChunk chunk) {
        if (((int) this.level.getGameTime() + chunk.getPos().x() * 31 + chunk.getPos().z() * 17 & READ_AGAIN) == 0) {
            this.read(chunk);
        }
    }

    /**
     * Reads the biomes and structures of a chunk, and tells the chunks around it. {@code armora$possibleSpawns} has one bit
     * for each {@link MobCategory#ordinal()} that may find a mob from a chunk.
     */
    public void read(final LevelChunk chunk) {
        final long now = this.level.getGameTime() >> 8;
        if (now != this.period) {
            this.period = now;
            this.categoriesOfBiomes.clear();
            this.usable = this.level.environmentAttributes().armora$isBiomeOnly(EnvironmentAttributes.NATURAL_MOB_SPAWNS)
                && listsMobsAsUsual(this.level.getChunkSource().getGenerator());
        }
        if (!this.usable) {
            chunk.armora$ownSpawns = EVERYTHING;
            chunk.armora$possibleSpawns = EVERYTHING;
            return;
        }

        this.found = 1 << MobCategory.MONSTER.ordinal();
        for (final LevelChunkSection section : chunk.getSections()) {
            section.getBiomes().forEachInPalette(biome -> this.found |= this.categoriesOf(biome));
        }
        for (final Structure structure : chunk.getAllReferences().keySet()) {
            for (final Map.Entry<MobCategory, StructureSpawnOverride> mobs : structure.spawnOverrides().entrySet()) {
                if (!mobs.getValue().spawns().isEmpty()) {
                    this.found |= 1 << mobs.getKey().ordinal();
                }
            }
        }

        final int own = this.found;
        int possible = own;
        for (int dz = -CHUNKS_AROUND; dz <= CHUNKS_AROUND; dz++) {
            for (int dx = -CHUNKS_AROUND; dx <= CHUNKS_AROUND; dx++) {
                final LevelChunk other = this.level.getChunkSource().moonrise$getFullChunkIfLoaded(chunk.getPos().x() + dx, chunk.getPos().z() + dz);
                if (other != null && other != chunk) {
                    possible |= other.armora$ownSpawns;
                    other.armora$possibleSpawns |= own;
                }
            }
        }
        chunk.armora$ownSpawns = own;
        chunk.armora$possibleSpawns = possible;
    }

    /** Called after one biome of a chunk was set, or any number of them when it is null. */
    public static void changed(final LevelChunk chunk, final @Nullable Holder<Biome> biome) {
        // A chunk of another thread is not in the world yet. It is read when it gets there.
        if (!TickThread.isTickThread() || ((ServerLevel) chunk.getLevel()).getChunkIfLoaded(chunk.getPos().x(), chunk.getPos().z()) != chunk) {
            return;
        }
        final EmptySpawns spawns = ((ServerLevel) chunk.getLevel()).getChunkSource().armora$emptySpawns;
        if (biome == null || chunk.armora$ownSpawns != EVERYTHING && (spawns.categoriesOf(biome) & ~chunk.armora$ownSpawns) != 0) {
            spawns.read(chunk);
        }
    }

    private int categoriesOf(final Holder<Biome> biome) {
        int categories = this.categoriesOfBiomes.getOrDefault(biome.value(), 0);
        if (categories == 0) {
            final MobSpawnSettings mobs = this.level.environmentAttributes().armora$getBiomeValue(EnvironmentAttributes.NATURAL_MOB_SPAWNS, biome);
            categories = 1 << MobCategory.MONSTER.ordinal();
            for (final MobCategory category : MobCategory.values()) {
                if (!mobs.getMobsToSpawn(category).isEmpty()) {
                    categories |= 1 << category.ordinal();
                }
            }
            this.categoriesOfBiomes.put(biome.value(), categories);
        }
        return categories;
    }

    private static boolean listsMobsAsUsual(ChunkGenerator generator) {
        while (generator.getClass() == CustomChunkGenerator.class) {
            generator = ((CustomChunkGenerator) generator).getDelegate(); // It only passes the question on.
        }
        try {
            return generator.getClass().getMethod("getMobsAt", Level.class, StructureManager.class, MobCategory.class, BlockPos.class)
                .getDeclaringClass() == ChunkGenerator.class;
        } catch (final NoSuchMethodException e) {
            return false;
        }
    }
}
