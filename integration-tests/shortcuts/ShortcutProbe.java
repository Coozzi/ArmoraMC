package org.mcserver.test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftLivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.mcserver.acceleration.BehaviorList;
import org.mcserver.acceleration.RedstoneSignals;
import org.mcserver.acceleration.TouchedBlocks;

/**
 * Gives a server the same work with and without the shortcuts. The digests that both servers print must be equal.
 *
 * <ul>
 *   <li>{@code shortcutprobe load X} loads a row of chunks.
 *   <li>{@code shortcutprobe signals N SEED} fills a small space N times with random blocks and compares each redstone lookup of
 *       the server with the short one, at every position. This needs a server without the switches.
 *   <li>{@code shortcutprobe circuits N SEED LISTEN} builds random circuits, changes blocks for 30 ticks and prints a digest of
 *       all blocks. With LISTEN=1 a listener also adds every physics event, so the order of updates counts. With 2 it cancels some.
 *   <li>{@code shortcutprobe touch N SEED} moves entities through random blocks and prints a digest of what this did to them.
 *   <li>{@code shortcutprobe brains} lets mobs with a brain live for 100 ticks and compares both ways to walk through behaviors.
 * </ul>
 */
public final class ShortcutProbe extends JavaPlugin implements Listener {
    private static final int FLOOR = 200, SIZE = 12;
    private static final String[] PARTS = {"redstone_wire", "redstone_wire", "redstone_wire", "redstone_wire", "redstone_wire", "redstone_wire", "redstone_lamp",
        "redstone_lamp", "redstone_torch", "redstone_wall_torch", "repeater", "repeater", "comparator", "lever", "stone_button", "redstone_block", "observer", "target",
        "piston", "sticky_piston", "stone", "stone", "stone", "glass", "smooth_stone_slab", "stone_stairs", "oak_trapdoor", "iron_trapdoor", "iron_door", "oak_fence_gate",
        "note_block", "hopper", "powered_rail", "activator_rail", "copper_bulb", "bell", "tnt_dummy", "slime_block", "honey_block", "trapped_chest", "lectern", "jukebox",
        "daylight_detector", "lightning_rod", "sculk_sensor", "calibrated_sculk_sensor", "tripwire_hook", "stone_pressure_plate", "detector_rail", "oak_leaves", "iron_bars",
        "shulker_box", "soul_sand", "mud", "composter", "barrel", "crafter", "chiseled_bookshelf", "moving_piston", "scaffolding", "dirt_path", "snow", "air", "air", "air"};
    /** Left out of circuits: what depends on time, chance or entities. */
    private static final Set<String> UNSTEADY = Set.of("stone_pressure_plate", "detector_rail", "sculk_sensor", "calibrated_sculk_sensor", "daylight_detector",
        "tripwire_hook", "crafter", "moving_piston", "bell", "lightning_rod", "trapped_chest", "lectern", "jukebox", "shulker_box");
    private static final String[] TOUCHED = {"air", "air", "air", "air", "air", "air", "stone", "grass_block", "short_grass", "poppy", "tall_grass", "white_carpet", "snow", "torch",
        "stone_slab", "oak_leaves", "fire", "soul_fire", "campfire", "cobweb", "powder_snow", "sweet_berry_bush", "cactus", "water", "lava", "hopper", "stone_pressure_plate",
        "oak_pressure_plate", "tripwire", "detector_rail", "rail", "big_dripleaf", "bubble_column", "honey_block", "slime_block", "wither_rose", "water_cauldron", "lava_cauldron",
        "powder_snow_cauldron", "cauldron", "lily_pad", "frogspawn", "oak_fence", "oak_slab", "seagrass", "kelp", "nether_portal", "end_portal", "magma_block", "ladder", "vine",
        "mangrove_roots", "pointed_dripstone", "turtle_egg", "wheat", "farmland", "composter"};
    private static final List<EntityType<?>> ENTITIES = List.of(EntityTypes.ZOMBIE, EntityTypes.COW, EntityTypes.CHICKEN, EntityTypes.VILLAGER, EntityTypes.SPIDER, EntityTypes.SLIME,
        EntityTypes.IRON_GOLEM, EntityTypes.ENDERMAN, EntityTypes.SHULKER, EntityTypes.SQUID, EntityTypes.STRIDER, EntityTypes.SNOW_GOLEM, EntityTypes.ITEM, EntityTypes.EXPERIENCE_ORB,
        EntityTypes.OAK_BOAT, EntityTypes.MINECART, EntityTypes.ARROW, EntityTypes.SNOWBALL, EntityTypes.ENDER_PEARL, EntityTypes.TNT, EntityTypes.FALLING_BLOCK, EntityTypes.VEX,
        EntityTypes.WIND_CHARGE, EntityTypes.ARMOR_STAND, EntityTypes.INTERACTION);
    private static final List<Class<? extends org.bukkit.entity.LivingEntity>> THINKERS = List.of(org.bukkit.entity.Villager.class, org.bukkit.entity.Villager.class,
        org.bukkit.entity.Villager.class, org.bukkit.entity.Villager.class, org.bukkit.entity.Piglin.class, org.bukkit.entity.Hoglin.class, org.bukkit.entity.Axolotl.class,
        org.bukkit.entity.Goat.class, org.bukkit.entity.Frog.class, org.bukkit.entity.Allay.class, org.bukkit.entity.Camel.class, org.bukkit.entity.Sniffer.class,
        org.bukkit.entity.Armadillo.class, org.bukkit.entity.Breeze.class, org.bukkit.entity.Zoglin.class);

    private World world;
    private ServerLevel level;
    private long digest, events;
    private boolean cancelling;
    /** With -Dshortcutprobe.log=FILE, what goes into the digests is also written to a file, to find the first difference. */
    private java.io.PrintWriter log;

    @Override public void onEnable() {
        final String file = System.getProperty("shortcutprobe.log");
        if (file == null) return;
        try {
            log = new java.io.PrintWriter(new java.io.BufferedWriter(new java.io.FileWriter(file)));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override public void onDisable() {
        if (log != null) log.close();
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || args.length == 0) return false;
        world = Bukkit.getWorlds().getFirst();
        level = ((CraftWorld) world).getHandle();
        try {
            switch (args[0]) {
                case "load" -> load(Integer.parseInt(args[1]));
                case "signals" -> signals(Integer.parseInt(args[1]), new Random(Long.parseLong(args[2])));
                case "circuits" -> circuits(Integer.parseInt(args[1]), new Random(Long.parseLong(args[2])), Integer.parseInt(args[3]));
                case "touch" -> touch(Integer.parseInt(args[1]), Long.parseLong(args[2]));
                case "brains" -> brains();
                default -> { return false; }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return true;
    }

    private void load(int x) {
        for (int z = -2; z <= 2; z++) world.addPluginChunkTicket(x, z, this);
        getLogger().info("SHORTCUT_LOADED row=" + x);
    }

    private static List<BlockState> states(String[] names, Set<String> without) {
        final List<BlockState> all = new ArrayList<>();
        for (final String name : names) {
            if (without.contains(name)) continue;
            BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.withDefaultNamespace(name)).ifPresent(block -> all.add(block.defaultBlockState()));
        }
        return all;
    }

    private static BlockState any(List<BlockState> states, Random random) {
        final List<BlockState> forms = states.get(random.nextInt(states.size())).getBlock().getStateDefinition().getPossibleStates();
        return forms.get(random.nextInt(forms.size()));
    }

    private void mix(long value) {
        digest = (digest ^ value) * 0x100000001B3L;
        digest ^= digest >>> 29;
    }

    // --- redstone lookups ---

    /** Makes the original method visible. */
    private static final class Original extends DefaultRedstoneWireEvaluator {
        Original() { super((RedstoneWireBlock) Blocks.REDSTONE_WIRE); }
        int incoming(Level level, BlockPos pos) { return getIncomingWireSignal(level, pos); }
    }

    private void signals(int rounds, Random random) {
        final List<BlockState> parts = states(PARTS, Set.of());
        final RedstoneWireBlock wire = (RedstoneWireBlock) Blocks.REDSTONE_WIRE;
        final Original original = new Original();
        final int flags = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;
        long compared = 0, powered = 0;
        int different = 0;
        String first = "";
        for (int round = 0; round < rounds; round++) {
            for (final BlockPos pos : BlockPos.betweenClosed(0, FLOOR, 0, 6, FLOOR + 3, 6)) level.setBlock(pos.immutable(), any(parts, random), flags);
            for (int x = 1; x < 6; x++) for (int y = FLOOR + 1; y < FLOOR + 3; y++) for (int z = 1; z < 6; z++) {
                final BlockPos pos = new BlockPos(x, y, z);
                final BlockState state = level.getBlockState(pos);
                String wrong = null;
                for (final boolean signal : new boolean[] {true, false}) {
                    wire.shouldSignal = signal;
                    final int direct = level.getDirectSignalTo(pos), best = level.getBestNeighborSignal(pos);
                    if (direct != RedstoneSignals.directSignalTo(level, pos)) wrong = "directSignalTo";
                    if (best != RedstoneSignals.bestNeighborSignal(level, pos)) wrong = "bestNeighborSignal";
                    if (level.hasNeighborSignal(pos) != RedstoneSignals.hasNeighborSignal(level, pos)) wrong = "hasNeighborSignal";
                    if (best > 0) powered++;
                    compared += 3;
                }
                wire.shouldSignal = true;
                if (original.incoming(level, pos) != RedstoneSignals.incomingWireSignal(level, pos, wire)) wrong = "incomingWireSignal";
                compared++;
                if (state.is(wire)) {
                    final int power = state.getValue(RedstoneWireBlock.POWER);
                    for (final Direction side : Direction.Plane.HORIZONTAL) {
                        final int expected = state.getSignal(level, pos, side.getOpposite());
                        if (expected != (power > 0 && RedstoneSignals.wirePowers(level, state, pos, side) ? power : 0)) wrong = "wirePowers";
                        compared++;
                    }
                }
                if (wrong != null && different++ == 0) first = " first: " + wrong + " at " + pos + " " + state;
            }
        }
        clear();
        getLogger().info("SHORTCUT_SIGNALS on=" + (RedstoneSignals.ENABLED ? 1 : 0) + " compared=" + compared + " powered=" + powered + " different=" + different + first);
    }

    /** An empty space inside a wall that water cannot leave, without anything that an earlier part of the test left behind. */
    private void clear() {
        final int flags = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;
        removeEntities();
        for (final BlockPos pos : BlockPos.betweenClosed(-3, FLOOR - 3, -3, SIZE + 3, FLOOR + 8, SIZE + 3)) {
            final boolean wall = pos.getX() == -3 || pos.getX() == SIZE + 3 || pos.getZ() == -3 || pos.getZ() == SIZE + 3 || pos.getY() == FLOOR + 8;
            level.setBlock(pos.immutable(), (pos.getY() < FLOOR ? Blocks.STONE : wall ? Blocks.BARRIER : Blocks.AIR).defaultBlockState(), flags);
        }
        final BoundingBox all = new BoundingBox(-4, FLOOR - 4, -4, SIZE + 4, FLOOR + 9, SIZE + 4);
        level.getBlockTicks().clearArea(all);
        level.getFluidTicks().clearArea(all);
    }

    private void removeEntities() {
        for (final org.bukkit.entity.Entity entity : world.getEntities()) if (!(entity instanceof org.bukkit.entity.Player)) entity.remove();
    }

    // --- circuits ---

    @EventHandler public void on(BlockPhysicsEvent event) {
        events++;
        mix(event.getBlock().getBlockKey() * 31 + event.getSourceBlock().getBlockKey());
        mix(event.getChangedBlockData().getAsString().hashCode());
        if (log != null) log.println("event " + at(event.getBlock()) + " from " + at(event.getSourceBlock()) + " " + event.getChangedBlockData().getAsString());
        if (cancelling && (event.getBlock().getX() * 7 + event.getBlock().getZ() + events) % 23 == 0) event.setCancelled(true);
    }

    private static String at(org.bukkit.block.Block block) {
        return block.getX() + "," + block.getY() + "," + block.getZ();
    }

    /** Adds all blocks to the digest and returns a number for them alone. */
    private long digestBlocks() {
        long blocks = 0;
        for (final BlockPos pos : BlockPos.betweenClosed(-2, FLOOR - 1, -2, SIZE + 2, FLOOR + 6, SIZE + 2)) {
            final int id = Block.getId(level.getBlockState(pos));
            mix(id);
            blocks = blocks * 0x100000001B3L + id;
        }
        if (log != null) log.println("blocks " + blocks);
        return blocks;
    }

    private void circuits(int rounds, Random random, int listen) {
        final List<BlockState> parts = states(PARTS, UNSTEADY);
        clear();
        final int[] changes = new int[1];
        new BukkitRunnable() {
            private int tick;
            private long last;
            @Override public void run() {
                if (tick == 0) {
                    digest = events = 0;
                    cancelling = listen == 2;
                    if (listen > 0) Bukkit.getPluginManager().registerEvents(ShortcutProbe.this, ShortcutProbe.this);
                }
                if (tick == rounds * 30) {
                    cancel();
                    if (listen > 0) HandlerList.unregisterAll((Listener) ShortcutProbe.this);
                    clear();
                    getLogger().info("SHORTCUT_CIRCUITS digest=" + digest + " events=" + events + " changes=" + changes[0]);
                    return;
                }
                if (tick++ % 30 == 0) {
                    clear();
                    for (int i = 0; i < 260; i++) put(any(parts, random), random);
                }
                // What the circuit did on its own since the last look.
                if (digestBlocks() != last) changes[0]++;
                for (int i = 0; i < 6; i++) {
                    final BlockPos at = new BlockPos(random.nextInt(SIZE), FLOOR + random.nextInt(2), random.nextInt(SIZE));
                    final BlockState state = level.getBlockState(at);
                    if (state.is(Blocks.LEVER) || state.is(Blocks.REDSTONE_BLOCK)) put(random.nextBoolean() ? Blocks.AIR.defaultBlockState() : state.is(Blocks.LEVER) ? state.cycle(net.minecraft.world.level.block.LeverBlock.POWERED) : state, at);
                    else put(random.nextInt(3) == 0 ? Blocks.REDSTONE_BLOCK.defaultBlockState() : any(parts, random), at);
                }
                last = digestBlocks();
            }
        }.runTaskTimer(this, 70, 1); // a redstone torch remembers for 60 ticks how often it was switched
    }

    private void put(BlockState state, Random random) {
        put(state, new BlockPos(random.nextInt(SIZE), FLOOR + (random.nextInt(4) == 0 ? 1 + random.nextInt(2) : 0), random.nextInt(SIZE)));
    }

    private void put(BlockState state, BlockPos at) {
        final BlockData data = state.asBlockData();
        world.getBlockAt(at.getX(), at.getY(), at.getZ()).setBlockData(data, true);
    }

    // --- touched blocks ---

    private static double near(Random random, double value) {
        return switch (random.nextInt(4)) {
            case 0 -> Math.rint(value) + new double[] {0, 1.0E-7, 1.0E-5, 2.0E-5, 0.001}[random.nextInt(5)] * (random.nextBoolean() ? 1 : -1);
            case 1 -> Math.rint(value * 16) / 16;
            default -> value;
        };
    }

    private static double step(Random random) {
        return switch (random.nextInt(4)) { case 0 -> 0.0; case 1 -> (random.nextDouble() - 0.5) * 2.5; default -> (random.nextDouble() - 0.5) * 0.4; };
    }

    private void touch(int cases, long seed) throws ReflectiveOperationException {
        final List<BlockState> blocks = states(TOUCHED, Set.of());
        final Class<?> movement = Arrays.stream(Entity.class.getDeclaredClasses()).filter(c -> c.getSimpleName().equals("Movement")).findFirst().orElseThrow();
        final Constructor<?> made = movement.getDeclaredConstructor(Vec3.class, Vec3.class, Optional.class);
        final Method apply = Entity.class.getDeclaredMethod("applyEffectsFromBlocks", List.class);
        final Field stuck = Entity.class.getDeclaredField("stuckSpeedMultiplier");
        for (final java.lang.reflect.AccessibleObject o : new java.lang.reflect.AccessibleObject[] {made, apply, stuck}) o.setAccessible(true);
        final int flags = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;
        digest = 0;
        int harmless = 0, affected = 0;
        for (int i = 0; i < cases; i++) {
            final Random random = new Random(seed * 1_000_003 + i);
            removeEntities(); // a pressure plate would find them
            // Many places hold nothing but blocks without effects, as in an ordinary world.
            final boolean plain = random.nextInt(3) == 0;
            for (final BlockPos pos : BlockPos.betweenClosed(-1, FLOOR - 1, -1, 3, FLOOR + 3, 3)) {
                final BlockState state = random.nextInt(plain ? 1 : 3) == 0 ? any(plain ? blocks.subList(0, 16) : blocks, random) : pos.getY() < FLOOR ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
                level.setBlock(pos.immutable(), state, flags);
            }
            final List<BlockState> start = new ArrayList<>();
            if (log != null) for (final BlockPos pos : BlockPos.betweenClosed(-1, FLOOR - 1, -1, 3, FLOOR + 3, 3)) start.add(level.getBlockState(pos));
            final Entity entity = ENTITIES.get(random.nextInt(ENTITIES.size())).create(level, EntitySpawnReason.COMMAND);
            entity.getRandom().setSeed(i);
            level.getRandom().setSeed(i);
            final List<Object> movements = new ArrayList<>();
            Vec3 at = new Vec3(near(random, 0.5 + random.nextDouble() * 2), near(random, FLOOR + random.nextDouble() * 1.5), near(random, 0.5 + random.nextDouble() * 2));
            boolean nothing = TouchedBlocks.applies(entity);
            final Method box = boxes(entity.getClass());
            for (int n = random.nextInt(3); n >= 0; n--) {
                final Vec3 to = at.add(step(random), step(random), step(random));
                nothing = nothing && TouchedBlocks.allHarmless(level, (net.minecraft.world.phys.AABB) box.invoke(entity, at), (net.minecraft.world.phys.AABB) box.invoke(entity, to));
                movements.add(made.newInstance(at, to, random.nextBoolean() ? Optional.of(to.subtract(at).add(step(random), 0, step(random))) : Optional.empty()));
                at = to;
            }
            entity.setPos(at);
            entity.setOnGround(random.nextBoolean());
            entity.setDeltaMovement(new Vec3(step(random), step(random), step(random)));
            entity.fallDistance = random.nextInt(4);
            if (random.nextInt(4) == 0) entity.setRemainingFireTicks(40);
            if (random.nextInt(4) == 0) entity.setTicksFrozen(20);
            final String before = look(entity, stuck);
            apply.invoke(entity, movements);
            final String after = look(entity, stuck);
            if (!after.equals(before)) affected++;
            if (nothing) harmless++;
            mix(after.hashCode());
            final StringBuilder changed = new StringBuilder();
            int n = 0;
            for (final BlockPos pos : BlockPos.betweenClosed(-1, FLOOR - 1, -1, 3, FLOOR + 3, 3)) {
                final BlockState state = level.getBlockState(pos);
                mix(Block.getId(state));
                if (log != null && start.get(n++) != state) changed.append(' ').append(pos.toShortString()).append(' ').append(start.get(n - 1)).append(" -> ").append(state);
            }
            if (log != null) log.println("touch " + seed + "/" + i + " " + entity.getType() + " harmless=" + nothing + " [" + before + "] -> [" + after + "] start " + start.stream().map(Block::getId).toList().hashCode() + " changed" + changed);
            entity.discard();
        }
        clear();
        getLogger().info("SHORTCUT_TOUCH on=" + (TouchedBlocks.ENABLED ? 1 : 0) + " digest=" + digest + " cases=" + cases + " harmless=" + harmless + " affected=" + affected);
    }

    private static Method boxes(Class<?> type) throws NoSuchMethodException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (final Method m : c.getDeclaredMethods()) {
                if (m.getName().equals("makeBoundingBox") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Vec3.class && !m.isBridge()) { m.setAccessible(true); return m; }
            }
        }
        throw new NoSuchMethodException("makeBoundingBox");
    }

    private static String look(Entity entity, Field stuck) throws ReflectiveOperationException {
        return entity.getRemainingFireTicks() + " " + entity.getTicksFrozen() + " " + stuck.get(entity) + " " + entity.getDeltaMovement() + " " + entity.fallDistance + " "
            + (entity.portalProcess != null) + " " + entity.isInPowderSnow + " " + entity.isAlive() + " " + (entity instanceof LivingEntity living ? living.getHealth() + " " + living.getActiveEffects() : "");
    }

    // --- behaviors ---

    @SuppressWarnings("unchecked")
    private static String compare(LivingEntity entity) throws ReflectiveOperationException {
        final Field field = Brain.class.getDeclaredField("availableBehaviorsByPriority");
        field.setAccessible(true);
        final var maps = (Map<Integer, Map<Activity, Set<BehaviorControl<? super LivingEntity>>>>) field.get(entity.getBrain());
        final List<Object> expected = new ArrayList<>(), found = new ArrayList<>(), running = new ArrayList<>();
        for (final var byActivity : maps.values()) for (final var group : byActivity.entrySet()) for (final var behavior : group.getValue()) {
            expected.add(group.getKey());
            expected.add(behavior);
            if (behavior.getStatus() == Behavior.Status.RUNNING) running.add(behavior);
        }
        final BehaviorList<LivingEntity> list = new BehaviorList<>(maps);
        for (int i = 0; i < list.activities.length; i++) for (final var behavior : list.behaviors[i]) {
            found.add(list.activities[i]);
            found.add(behavior);
        }
        if (!same(expected, found)) return "other behaviors: " + found.size() / 2 + " instead of " + expected.size() / 2;
        final List<?> answer = entity.getBrain().getRunningBehaviors();
        return same(running, answer) ? null : "other running behaviors: " + answer.size() + " instead of " + running.size();
    }

    private static boolean same(List<?> a, List<?> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (a.get(i) != b.get(i)) return false;
        return true;
    }

    private void brains() {
        clear();
        final List<LivingEntity> mobs = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            mobs.add(((CraftLivingEntity) world.spawn(new Location(world, 1.5 + i % 6 * 1.7, FLOOR, 1.5 + i / 6 * 2), THINKERS.get(i % THINKERS.size()), mob -> mob.setPersistent(true))).getHandle());
        }
        // A bed, a bell and a barrel, so that villagers take a job and get a new brain.
        for (int i = 0; i < 6; i++) put(Blocks.BARREL.defaultBlockState(), new BlockPos(i * 2, FLOOR, 11));
        final int[] counts = new int[3];
        final String[] first = {""};
        final Set<Object> brains = new HashSet<>();
        new BukkitRunnable() {
            private int tick;
            @Override public void run() {
                try {
                    for (final LivingEntity mob : mobs) {
                        if (!mob.isAlive()) continue;
                        brains.add(mob.getBrain());
                        final String wrong = compare(mob);
                        counts[0]++;
                        counts[2] += mob.getBrain().getRunningBehaviors().size();
                        if (wrong != null && counts[1]++ == 0) first[0] = " first: " + mob.getType() + ", " + wrong;
                        // A brain without behaviors must stay without them.
                        if (tick == 299) {
                            mob.getBrain().removeAllBehaviors();
                            if (!mob.getBrain().getRunningBehaviors().isEmpty() && counts[1]++ == 0) first[0] = " first: " + mob.getType() + " keeps removed behaviors";
                        }
                    }
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                if (++tick < 300) return;
                cancel();
                final int alive = (int) mobs.stream().filter(LivingEntity::isAlive).count();
                mobs.forEach(Entity::discard);
                getLogger().info("SHORTCUT_BRAINS on=" + (BehaviorList.ENABLED ? 1 : 0) + " compared=" + counts[0] + " running=" + counts[2] + " alive=" + alive + " brains=" + brains.size() + " different=" + counts[1] + first[0]);
            }
        }.runTaskTimer(this, 1, 1);
    }
}
