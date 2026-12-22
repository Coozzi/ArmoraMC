package org.mcserver.test;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.mcserver.acceleration.SpreadSaveAll;

/**
 * Console-only timing of player saves on a disposable loopback server.
 *
 * <p>{@code playersave run ROUNDS} fills each inventory with distinct named items, then alternates between
 * {@code Bukkit.savePlayers()} and {@code save-all} every 40 ticks and records how long each call blocks,
 * and the slowest tick from each {@code save-all} to the next call.
 *
 * <p>{@code playersave check} compares the experience level in each player file with the player after
 * queued, completed and interrupted {@code save-all} requests.
 */
public final class PlayerSaveProbe extends JavaPlugin implements Listener {
    private static final int WARMUP = 6;

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender()) return true;
        if (args[0].equals("check")) {
            // Commands dispatched while a command runs wait for it to end, so start outside this one.
            Bukkit.getScheduler().runTaskLater(this, this::single, 1L);
            return true;
        }
        int rounds = Integer.parseInt(args[1]);
        for (Player player : Bukkit.getOnlinePlayers()) fill(player);
        List<Long> players = new ArrayList<>(), saveAll = new ArrayList<>(), worst = new ArrayList<>();
        Bukkit.getPluginManager().registerEvents(this, this);
        new BukkitRunnable() {
            private int n;
            @Override public void run() {
                int round = n / 2;
                boolean all = (n++ & 1) == 1;
                if (!all && round > WARMUP) worst.add(slowest);
                slowest = 0;
                if (round == rounds + WARMUP) {
                    cancel();
                    getLogger().info("PLAYERSAVE_DONE {\"online\":" + Bukkit.getOnlinePlayers().size()
                        + ",\"players\":" + players + ",\"saveAll\":" + saveAll
                        + ",\"worstTick\":" + worst + "}");
                    return;
                }
                // Statistics change on their own, change the saved player data too.
                for (Player player : Bukkit.getOnlinePlayers()) player.setLevel(round + 1);
                long start = System.nanoTime();
                if (all) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all");
                else Bukkit.savePlayers();
                long ns = System.nanoTime() - start;
                if (round >= WARMUP) (all ? saveAll : players).add(ns);
            }
        }.runTaskTimer(this, 100L, 40L);
        return true;
    }

    private long slowest;

    @EventHandler public void tick(ServerTickEndEvent event) {
        this.slowest = Math.max(this.slowest, Math.round(event.getTickDuration() * 1e6));
    }

    private int failures;
    private int level = 100;

    private void expect(String step, int actual, int min, int max) {
        boolean ok = actual >= min && actual <= max;
        if (!ok) this.failures++;
        getLogger().info("PLAYERSAVE_STEP {\"step\":\"" + step + "\",\"actual\":" + actual + ",\"min\":" + min
            + ",\"max\":" + max + ",\"ok\":" + ok + "}");
    }

    private static Path file(Player player) {
        return MinecraftServer.getServer().getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player.getUniqueId() + ".dat");
    }

    private static int savedLevel(Player player) {
        try {
            return Files.exists(file(player))
                ? NbtIo.readCompressed(file(player), NbtAccounter.unlimitedHeap()).getIntOr("XpLevel", -1) : -1;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Gives everyone a new level, which no file contains yet. */
    private void change() {
        this.level++;
        for (Player player : Bukkit.getOnlinePlayers()) player.setLevel(this.level);
        expect("files current before saving", current(), 0, 0);
    }

    private static int current() {
        int count = 0;
        for (Player player : Bukkit.getOnlinePlayers()) if (savedLevel(player) == player.getLevel()) count++;
        return count;
    }

    private static void console(String command) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
    }

    private static final boolean ON = SpreadSaveAll.PLAYERS;

    /** Counts current files after each tick until all are, then continues. */
    private void follow(int min, int max, Runnable then) {
        List<Integer> seen = new ArrayList<>();
        new BukkitRunnable() {
            @Override public void run() {
                seen.add(current());
                if (seen.getLast() == Bukkit.getOnlinePlayers().size() || seen.size() > max + 5) {
                    cancel();
                    getLogger().info("PLAYERSAVE_SEEN " + seen);
                    expect("ticks until every file is current", seen.size(), min, max);
                    then.run();
                }
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    private void single() {
        int online = Bukkit.getOnlinePlayers().size();
        change();
        console("save-all");
        expect("files current when save-all returns", current(), ON ? 0 : online, ON ? 0 : online);
        // Few enough players to need one save per tick.
        follow(ON ? Math.min(online, SpreadSaveAll.MAX_TICKS) : 1, SpreadSaveAll.MAX_TICKS + 1, () -> repeated(1));
    }

    /** Requests that keep arriving must still reach every player. */
    private void repeated(int every) {
        change();
        int target = this.level;
        new BukkitRunnable() {
            private int n;
            @Override public void run() {
                if (n < 5 * Bukkit.getOnlinePlayers().size()) {
                    if (n++ % every == 0) console("save-all");
                    return;
                }
                cancel();
                int saved = 0;
                for (Player player : Bukkit.getOnlinePlayers()) if (savedLevel(player) == target) saved++;
                expect("files current under save-all every " + every + " ticks", saved, Bukkit.getOnlinePlayers().size(), Bukkit.getOnlinePlayers().size());
                // Leave no request behind for the next step.
                Bukkit.savePlayers();
                if (every == 1) repeated(3);
                else immediate();
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    /** Full saves during a queued request are complete when they return, and save-off completes it. */
    private void immediate() {
        int online = Bukkit.getOnlinePlayers().size();
        change();
        console("save-all");
        Bukkit.savePlayers();
        expect("files current after savePlayers() during a request", current(), online, online);
        change();
        console("save-all");
        console("save-all flush");
        expect("files current after save-all flush during a request", current(), online, online);
        change();
        console("save-all");
        console("save-off");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            console("save-on");
            expect("files current two ticks after save-off", current(), online, online);
            quit();
        }, 2L);
    }

    /**
     * Two players quit while requests keep arriving, and the driver reconnects them. They must get back the
     * state they quit with, and later requests must not put it back over newer changes.
     */
    private void quit() {
        change();
        List<Player> left = new ArrayList<Player>(Bukkit.getOnlinePlayers()).reversed();
        left = left.subList(0, Math.min(2, left.size()));
        List<String> names = left.stream().map(Player::getName).toList();
        int online = Bukkit.getOnlinePlayers().size();
        console("save-all");
        for (Player player : left) {
            player.setLevel(5000);
            player.kick();
            getLogger().info("PLAYERSAVE_REJOIN " + player.getName());
        }
        new BukkitRunnable() {
            private int ticks, joinedAt = -1;
            @Override public void run() {
                if (ticks++ % 3 == 0) console("save-all");
                if (joinedAt < 0 && Bukkit.getOnlinePlayers().size() == online) {
                    joinedAt = ticks;
                    int restored = 0;
                    for (String name : names) {
                        Player player = Bukkit.getPlayerExact(name);
                        if (player.getLevel() == 5000) restored++;
                        player.setLevel(6000);
                    }
                    expect("quit state restored on rejoin", restored, names.size(), names.size());
                }
                if (joinedAt < 0 ? ticks < 1200 : ticks < joinedAt + 3 * SpreadSaveAll.MAX_TICKS) return;
                cancel();
                int kept = 0;
                for (String name : names) {
                    Player player = Bukkit.getPlayerExact(name);
                    if (player != null && player.getLevel() == 6000 && savedLevel(player) == 6000) kept++;
                }
                expect("changes after rejoin kept", kept, names.size(), names.size());
                getLogger().info("PLAYERSAVE_STATUS " + SpreadSaveAll.status());
                getLogger().info("PLAYERSAVE_CHECKED players=" + ON + " maxTicks=" + SpreadSaveAll.MAX_TICKS
                    + " failures=" + failures);
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    private static void fill(Player player) {
        Material[] tools = {Material.DIAMOND_PICKAXE, Material.NETHERITE_SWORD, Material.BOW, Material.ELYTRA};
        for (int slot = 0; slot < 36; slot++) {
            ItemStack item = new ItemStack(slot < 18 ? tools[slot % tools.length] : Material.COBBLESTONE, slot < 18 ? 1 : 64);
            if (slot < 18) {
                int number = slot;
                item.editMeta(meta -> {
                    meta.displayName(Component.text(player.getName() + " item " + number));
                    meta.lore(List.of(Component.text("Line one " + number), Component.text("Line two")));
                    meta.addEnchant(Enchantment.UNBREAKING, 3, true);
                });
            }
            player.getInventory().setItem(slot, item);
        }
    }
}
