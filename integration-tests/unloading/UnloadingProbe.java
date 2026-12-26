package org.mcserver.test;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pig;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Moves entities into chunks that are not loaded, as an arrow or a boat gets there that is faster than the chunks.
 *
 * <ul>
 *   <li>{@code unloading leave X Z} loads the chunk and puts a cow into it that stays there.
 *   <li>{@code unloading push X Z N} moves N pigs into the chunk without loading it, one in every tick.
 *   <li>{@code unloading look X Z} prints whether the server still keeps something for this chunk.
 *   <li>{@code unloading count X Z} loads the chunk with its entities, prints how many of these cows and pigs it has, and lets it go.
 *       Wild animals do not count.
 * </ul>
 */
public final class UnloadingProbe extends JavaPlugin {
    private static final String OURS = "unloading";
    private World world;

    @Override public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        world.addPluginChunkTicket(0, 0, this);
    }

    /** Runs the action as soon as the chunk and its entities are loaded, and lets the chunk go afterwards. */
    private void loaded(int x, int z, Consumer<Chunk> action) {
        world.addPluginChunkTicket(x, z, this);
        Bukkit.getScheduler().runTaskTimer(this, task -> {
            if (!world.isChunkLoaded(x, z) || !world.getChunkAt(x, z).isEntitiesLoaded()) return;
            task.cancel();
            action.accept(world.getChunkAt(x, z));
            world.removePluginChunkTicket(x, z, this);
        }, 1, 1);
    }

    private static Location middle(World world, int x, int z) {
        return new Location(world, x * 16 + 8, 100, z * 16 + 8);
    }

    private static void still(LivingEntity animal) {
        animal.addScoreboardTag(OURS);
        animal.setAI(false);
        animal.setGravity(false);
    }

    private void push(int x, int z) {
        final Pig pig = world.spawn(middle(world, 0, 0), Pig.class, p -> {
            still(p);
        });
        final Location to = middle(world, x, z);
        ((CraftEntity) pig).getHandle().setPos(to.x(), to.y(), to.z());
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || args.length < 3) return false;
        final int x = Integer.parseInt(args[1]), z = Integer.parseInt(args[2]);
        final String place = " x=" + x + " z=" + z;
        switch (args[0]) {
            case "leave" -> loaded(x, z, chunk -> {
                world.spawn(middle(world, x, z), Cow.class, c -> {
                    still(c);
                });
                getLogger().info("UNLOADING_LEFT" + place);
            });
            case "push" -> {
                final int[] left = {Integer.parseInt(args[3])};
                Bukkit.getScheduler().runTaskTimer(this, task -> {
                    push(x, z);
                    if (--left[0] > 0) return;
                    task.cancel();
                    getLogger().info("UNLOADING_PUSHED" + place);
                }, 1, 1);
            }
            case "look" -> {
                final ServerLevel level = ((CraftWorld) world).getHandle();
                getLogger().info("UNLOADING_LOOK kept=" + (level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(x, z) == null ? 0 : 1) + place);
            }
            case "count" -> loaded(x, z, chunk -> {
                final List<Entity> all = Stream.of(chunk.getEntities()).filter(e -> e.getScoreboardTags().contains(OURS)).toList();
                getLogger().info("UNLOADING_COUNT cows=" + all.stream().filter(e -> e instanceof Cow).count() + " pigs=" + all.stream().filter(e -> e instanceof Pig).count()
                    + " all=" + all.size() + " different=" + all.stream().map(Entity::getUniqueId).distinct().count() + place);
            });
            default -> { return false; }
        }
        return true;
    }
}
