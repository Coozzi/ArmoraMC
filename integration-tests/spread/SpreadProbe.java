package org.mcserver.test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.mcserver.acceleration.SpreadSaveAll;

/**
 * Console-only checks of queued {@code save-all} chunk passes on a disposable server without players.
 *
 * <p>Every step edits one block in each loaded chunk and counts chunks that still have unsaved changes.
 * A chunk stops counting once it was snapshotted for saving. Run with a small time budget and tick limit
 * so that the minimum per tick decides the pace.
 */
public final class SpreadProbe extends JavaPlugin implements Listener {
    private static final int SIDE = 20;
    private static final Field UNSAVED;
    static {
        try {
            UNSAVED = ChunkAccess.class.getDeclaredField("unsaved");
            UNSAVED.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
    private static final int Y = 100;
    private World world;
    private int edits;
    private boolean saveInListener;
    private int unsavedAfterListenerSave = -1;
    private int failures;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender()) return true;
        this.world = Bukkit.getWorlds().getFirst();
        load(this.world, SIDE);
        // Later edits swap one opaque block for another. A light change would mark the chunk again a tick later.
        edit(this.world, SIDE, Material.STONE);
        // Let the new chunks and their light settle, then start from a completely saved world.
        Bukkit.getScheduler().runTaskLater(this, () -> {
            this.world.save();
            expect("baseline World.save()", unsaved(this.world, SIDE), 0, 0);
            single();
        }, 100L);
        return true;
    }

    private void load(World target, int side) {
        for (int x = 0; x < side; x++)
            for (int z = 0; z < side; z++) target.addPluginChunkTicket(x, z, this);
    }

    private void edit(World target, int side, Material material) {
        for (int x = 0; x < side; x++)
            for (int z = 0; z < side; z++) target.getBlockAt(x << 4, Y, z << 4).setType(material, false);
    }

    private void edit() {
        edit(this.world, SIDE, ++this.edits % 2 == 0 ? Material.STONE : Material.ANDESITE);
        expect("edited chunks", unsaved(this.world, SIDE), SIDE * SIDE, SIDE * SIDE);
    }

    // LevelChunk.isUnsaved() also reports chunks with scheduled ticks as time passes, edited or not.
    private static boolean edited(ChunkAccess chunk) {
        try {
            return UNSAVED.getBoolean(chunk);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int unsaved(World target, int side) {
        var chunks = ((CraftWorld) target).getHandle().getChunkSource();
        int count = 0;
        for (int x = 0; x < side; x++)
            for (int z = 0; z < side; z++) if (edited(chunks.getChunkNow(x, z))) count++;
        return count;
    }

    private static void console(String command) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
    }

    private void expect(String step, int actual, int min, int max) {
        boolean ok = actual >= min && actual <= max;
        if (!ok) this.failures++;
        getLogger().info("SPREAD_STEP {\"step\":\"" + step + "\",\"actual\":" + actual + ",\"min\":" + min
            + ",\"max\":" + max + ",\"ok\":" + ok + "}");
    }

    /** Counts unsaved chunks after each tick until none is left. */
    private void follow(List<Integer> left, Runnable then) {
        new BukkitRunnable() {
            @Override public void run() {
                int now = unsaved(world, SIDE);
                left.add(now);
                if (now == 0 || left.size() > 3 * SpreadSaveAll.MAX_TICKS) {
                    cancel();
                    getLogger().info("SPREAD_LEFT " + left);
                    then.run();
                }
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    private static final int ALL = SIDE * SIDE;
    private static final boolean ON = SpreadSaveAll.ENABLED;

    private void single() {
        edit();
        console("save-all");
        // The switch moves the chunk copies out of the command. Without it nothing is left.
        expect("unsaved after save-all", unsaved(this.world, SIDE), ON ? ALL : 0, ON ? ALL : 0);
        List<Integer> left = new ArrayList<>();
        follow(left, () -> {
            expect("ticks for one save-all", left.size(), ON ? 2 : 1, ON ? SpreadSaveAll.MAX_TICKS + 1 : 1);
            overlap();
        });
    }

    /** A request shortly before the first one's deadline gets its own full number of ticks. */
    private void overlap() {
        edit();
        console("save-all");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            // The first queue must still be open, or the second request overlaps nothing.
            expect("unsaved before the overlapping save-all", unsaved(this.world, SIDE), ON ? 1 : 0, ON ? ALL : 0);
            edit();
            console("save-all");
            List<Integer> left = new ArrayList<>();
            follow(left, () -> {
                int third = left.size() < 3 ? 0 : left.get(2);
                expect("unsaved three ticks after an overlapping save-all", third, ON ? ALL / 2 : 0, ON ? ALL : 0);
                expect("ticks for an overlapping save-all", left.size(), ON ? 4 : 1, ON ? SpreadSaveAll.MAX_TICKS + 1 : 1);
                repeated();
            });
        }, SpreadSaveAll.MAX_TICKS - 2L);
    }

    /** Requests that arrive every tick still reach every chunk. */
    private void repeated() {
        edit();
        new BukkitRunnable() {
            private int ticks;
            @Override public void run() {
                if (ticks++ < 2 * SpreadSaveAll.MAX_TICKS) {
                    console("save-all");
                    return;
                }
                cancel();
                expect("unsaved under save-all every tick", unsaved(world, SIDE), 0, 0);
                world.save();
                listener();
            }
        }.runTaskTimer(SpreadProbe.this, 1L, 1L);
    }

    /** World.save() from a save listener completes before it returns. */
    private void listener() {
        edit();
        this.saveInListener = true;
        console("save-all");
        expect("unsaved after World.save() in a save listener", this.unsavedAfterListenerSave, 0, 0);
        List<Integer> left = new ArrayList<>();
        follow(left, this::saveOff);
    }

    @EventHandler public void save(WorldSaveEvent event) {
        if (!this.saveInListener || event.getWorld() != this.world) return;
        this.saveInListener = false;
        this.world.save();
        this.unsavedAfterListenerSave = unsaved(this.world, SIDE);
    }

    /** save-off completes a queued save-all on the next tick. */
    private void saveOff() {
        edit();
        console("save-all");
        console("save-off");
        List<Integer> left = new ArrayList<>();
        follow(left, () -> {
            console("save-on");
            expect("ticks for save-all followed by save-off", left.size(), 1, 2);
            close();
        });
    }

    /** Closing a world without saving keeps what an earlier save-all promised, and nothing later. */
    private void close() {
        int side = 10;
        World other = flat();
        load(other, side);
        other.save();
        edit(other, side, Material.DIAMOND_BLOCK);
        expect("unload without a save", Bukkit.unloadWorld(other, false) ? 1 : 0, 1, 1);
        other = flat();
        load(other, side);
        expect("edits lost without save-all", count(other, side, Material.DIAMOND_BLOCK), 0, 0);
        edit(other, side, Material.GOLD_BLOCK);
        console("save-all");
        expect("unload right after save-all", Bukkit.unloadWorld(other, false) ? 1 : 0, 1, 1);
        other = flat();
        load(other, side);
        expect("edits kept by save-all", count(other, side, Material.GOLD_BLOCK), side * side, side * side);
        Bukkit.unloadWorld(other, false);
        getLogger().info("SPREAD_STATUS " + SpreadSaveAll.status());
        getLogger().info("SPREAD_DONE enabled=" + ON + " budgetNs=" + SpreadSaveAll.BUDGET_NS
            + " maxTicks=" + SpreadSaveAll.MAX_TICKS + " failures=" + this.failures);
    }

    private static World flat() {
        return new WorldCreator("spread_close").type(WorldType.FLAT).generateStructures(false).createWorld();
    }

    private static int count(World target, int side, Material material) {
        int count = 0;
        for (int x = 0; x < side; x++)
            for (int z = 0; z < side; z++) if (target.getBlockAt(x << 4, Y, z << 4).getType() == material) count++;
        return count;
    }
}
