package org.mcserver.test;

import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.block.CraftBiome;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.mcserver.acceleration.SpawnLookups;

/**
 * Reports what the test mode of {@code SpawnLookups} found, and starts and stops a listener while the server runs.
 *
 * <ul>
 *   <li>{@code spawnprobe status} prints the counters.
 *   <li>{@code spawnprobe cancel} registers a listener that cancels every natural spawn attempt, {@code spawnprobe allow}
 *       removes it. Both print how many attempts and spawns there were.
 *   <li>{@code spawnprobe masks} works out from every biome cell and structure which mob categories each loaded chunk in the
 *       world of the player may find within two chunks, and counts chunks that would skip one of them.
 *   <li>{@code spawnprobe write} writes lush caves into nine chunks and the structure with cats into another, past every method
 *       that the server watches.
 * </ul>
 */
public final class SpawnProbe extends JavaPlugin implements Listener {
    private final Listener canceller = new Listener() {
        @EventHandler public void onAttempt(PreCreatureSpawnEvent event) {
            if (event.getReason() != CreatureSpawnEvent.SpawnReason.NATURAL) return;
            attempts++;
            event.setCancelled(true);
        }
    };
    private long attempts, spawns;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onSpawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL) spawns++;
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || args.length != 1) return false;
        switch (args[0]) {
            case "status" -> getLogger().info("SPAWN_STATUS " + SpawnLookups.status());
            case "masks" -> masks(Bukkit.getOnlinePlayers().iterator().next());
            case "write" -> write(Bukkit.getOnlinePlayers().iterator().next().getLocation());
            case "cancel", "allow" -> {
                getLogger().info("SPAWN_COUNT attempts=" + attempts + " spawns=" + spawns);
                attempts = spawns = 0;
                if (args[0].equals("cancel")) Bukkit.getPluginManager().registerEvents(canceller, this);
                else HandlerList.unregisterAll(canceller);
            }
            default -> { return false; }
        }
        return true;
    }

    private void masks(Player player) {
        final ServerLevel level = ((CraftWorld) player.getWorld()).getHandle();
        int chunks = 0, wrong = 0, far = 0, structures = 0, skipping = 0;
        for (final Chunk loaded : player.getWorld().getLoadedChunks()) {
            final LevelChunk chunk = level.getChunkIfLoaded(loaded.getX(), loaded.getZ());
            final int near = around(level, chunk, 1, true), all = around(level, chunk, 2, true);
            chunks++;
            if ((all & ~chunk.armora$possibleSpawns) != 0) wrong++;
            if (all != near) far++;
            if (all != around(level, chunk, 2, false)) structures++;
            if (chunk.armora$possibleSpawns != -1 && Integer.bitCount(chunk.armora$possibleSpawns) < MobCategory.values().length - 1) skipping++;
        }
        getLogger().info("SPAWN_MASKS tick=" + Bukkit.getCurrentTick() + " chunks=" + chunks + " wrong=" + wrong + " far=" + far
            + " onlyByStructure=" + structures + " skipping=" + skipping);
    }

    private static int around(ServerLevel level, LevelChunk chunk, int radius, boolean structures) {
        int found = 0;
        for (int i = 0; i < (2 * radius + 1) * (2 * radius + 1); i++) {
            final LevelChunk other = level.getChunkIfLoaded(chunk.getPos().x() - radius + i % (2 * radius + 1), chunk.getPos().z() - radius + i / (2 * radius + 1));
            if (other == null) continue;
            Holder<Biome> last = null;
            for (final LevelChunkSection section : other.getSections()) {
                for (int cell = 0; cell < 64; cell++) {
                    final Holder<Biome> biome = section.getNoiseBiome(cell & 3, cell >> 2 & 3, cell >> 4);
                    if (biome == last) continue;
                    last = biome;
                    final var mobs = level.environmentAttributes().armora$getBiomeValue(EnvironmentAttributes.NATURAL_MOB_SPAWNS, biome);
                    for (final MobCategory category : MobCategory.values()) {
                        if (!mobs.getMobsToSpawn(category).isEmpty()) found |= 1 << category.ordinal();
                    }
                }
            }
            if (structures) {
                for (final var structure : other.getAllReferences().keySet()) {
                    for (final var entry : structure.spawnOverrides().entrySet()) {
                        if (!entry.getValue().spawns().isEmpty()) found |= 1 << entry.getKey().ordinal();
                    }
                }
            }
        }
        return found;
    }

    private void write(Location at) {
        final ServerLevel level = ((CraftWorld) at.getWorld()).getHandle();
        final int x = at.getChunk().getX(), z = at.getChunk().getZ();
        final Holder<Biome> biome = CraftBiome.bukkitToMinecraftHolder(org.bukkit.block.Biome.LUSH_CAVES);
        for (int i = 0; i < 9; i++) {
            for (final LevelChunkSection section : level.getChunk(x - 4 + i % 3, z - 4 + i / 3).getSections()) {
                for (int cell = 0; cell < 64; cell++) section.setNoiseBiome(cell & 3, cell >> 2 & 3, cell >> 4, biome);
            }
        }
        // There is no such building, so nothing spawns from it.
        final LevelChunk chunk = level.getChunk(x + 4, z - 4);
        chunk.addReferenceForStructure(level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getValueOrThrow(BuiltinStructures.SWAMP_HUT), chunk.getPos().pack());
        getLogger().info("SPAWN_WRITTEN");
    }
}
