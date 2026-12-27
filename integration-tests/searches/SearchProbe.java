package org.mcserver.test;

import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import ca.spottedleaf.moonrise.patches.poi_lookup.PoiAccess;
import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.behavior.YieldJobSite;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.AmphibiousNodeEvaluator;
import net.minecraft.world.level.pathfinder.FlyNodeEvaluator;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftVillager;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.mcserver.acceleration.SiteSearches;
import org.mcserver.acceleration.WalkSearch;

/**
 * Compares the shortened path and site searches with the original ones, in the same tick.
 *
 * <ul>
 *   <li>{@code searchprobe load X} loads a row of chunks, X from -5 to 9. {@code searchprobe build} then builds a field of
 *       obstacles, another one at the bottom of the world, and a small village: villagers in boats, in cells of one block, behind
 *       a fence and free ones, with beds, barrels and a bell.
 *   <li>{@code searchprobe paths N SEED} searches N paths twice for many kinds of mobs, changes blocks in between, and compares
 *       the path and every position that the search looked at. A subclass of the evaluator uses the original code.
 *   <li>{@code searchprobe sites N SEED} compares searches for sites with a list of all sites around.
 *   <li>{@code searchprobe loads} searches far away and checks which chunks this loaded.
 *   <li>{@code searchprobe time N} measures both path searches and an empty site search for the villagers of the village.
 *   <li>{@code searchprobe horde N} lets N zombies chase a target that walks in circles over natural ground, and
 *       {@code searchprobe horde 0} ends that and prints how long the ticks took.
 *   <li>{@code searchprobe villagers} counts jobs, homes and meeting points. {@code searchprobe offered} asks for villagers in
 *       boats and free ones whether another villager may leave them a barrel far away, and whether the barrel counts as within
 *       reach while they walk there. {@code searchprobe status} prints the counters of the test modes.
 * </ul>
 */
public final class SearchProbe extends JavaPlugin implements Listener {
    private static final int SIZE = 48, FLOOR = 200, VILLAGE = 64;
    private static final String[] GROUND = {"stone", "stone", "stone", "grass_block", "smooth_stone_slab", "soul_sand", "honey_block", "water", "lava",
        "magma_block", "powder_snow", "farmland", "dirt_path", "air", "ice", "oak_trapdoor[half=top]", "stone_slab[type=top]", "slime_block", "mud"};
    private static final String[] OBJECTS = {"oak_fence", "cobblestone_wall", "oak_fence_gate[open=false]", "oak_fence_gate[open=true]",
        "oak_door[half=lower,open=false]", "oak_door[half=lower,open=true]", "iron_door[half=lower]", "oak_trapdoor[open=false]",
        "oak_trapdoor[open=true]", "white_carpet", "stone_slab", "oak_stairs", "oak_leaves", "cactus", "sweet_berry_bush[age=3]", "campfire[lit=true]",
        "campfire[lit=false]", "rail", "powered_rail", "lily_pad", "snow[layers=3]", "cobweb", "fire", "wither_rose", "pointed_dripstone", "scaffolding",
        "chest", "lantern", "bamboo", "stone", "stone", "dirt", "water", "lava", "water[level=5]", "torch", "stonecutter", "azalea", "big_dripleaf",
        "powder_snow", "shulker_box", "cauldron", "lava_cauldron", "glass_pane", "ladder", "vine", "cocoa", "moving_piston", "honey_block", "bubble_column"};
    private static final String[] ABOVE = {"stone", "smooth_stone_slab", "stone_slab[type=top]", "oak_trapdoor[half=top]", "oak_door[half=upper,open=false]",
        "oak_leaves", "lantern[hanging=true]", "oak_fence", "water", "cobweb", "oak_door[half=upper,open=true]"};
    private static final List<EntityType<? extends Mob>> MOBS = List.of(EntityTypes.VILLAGER, EntityTypes.VILLAGER, EntityTypes.VILLAGER, EntityTypes.ZOMBIE, EntityTypes.IRON_GOLEM,
        EntityTypes.SPIDER, EntityTypes.CHICKEN, EntityTypes.RAVAGER, EntityTypes.ENDERMAN, EntityTypes.HORSE, EntityTypes.PIG, EntityTypes.CAT, EntityTypes.SKELETON, EntityTypes.STRIDER);
    private static final Map<String, Predicate<Holder<PoiType>>> SITES = new TreeMap<>(Map.of(
        "home", type -> type.is(PoiTypes.HOME), "meeting", type -> type.is(PoiTypes.MEETING), "fisherman", type -> type.is(PoiTypes.FISHERMAN),
        "any", type -> true, "none", type -> type.is(PoiTypes.LODESTONE)));

    private World world;
    /** The height of the field that a search uses: the upper one, or one with holes into the void. */
    private int floor = FLOOR, lowest;
    private ServerLevel level;
    private BlockData[] ground, objects, above;
    private final PathTypeCache[] caches = new PathTypeCache[2];
    private final List<BlockPos> changed = new ArrayList<>();

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || args.length == 0) return false;
        world = Bukkit.getWorlds().getFirst();
        level = ((CraftWorld) world).getHandle();
        lowest = world.getMinHeight() + 2;
        try {
            switch (args[0]) {
                case "load" -> load(Integer.parseInt(args[1]));
                case "build" -> build();
                case "paths" -> paths(Integer.parseInt(args[1]), new Random(Long.parseLong(args[2])));
                case "sites" -> sites(Integer.parseInt(args[1]), new Random(Long.parseLong(args[2])));
                case "loads" -> loads();
                case "time" -> time(Integer.parseInt(args[1]));
                // For a profiler: one of the two searches, over and over.
                case "spinoriginal" -> spinOriginal(Long.parseLong(args[1]));
                case "spinfast" -> spinFast(Long.parseLong(args[1]));
                case "horde" -> horde(Integer.parseInt(args[1]));
                case "villagers" -> villagers();
                case "offered" -> offered();
                case "status" -> getLogger().info("SEARCH_STATUS on=" + ((WalkSearch.ENABLED ? 1 : 0) + (SiteSearches.ENABLED ? 2 : 0)) + " " + WalkSearch.status() + " " + SiteSearches.status());
                default -> { return false; }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return true;
    }

    private void set(int x, int y, int z, BlockData data) {
        if (y < world.getMinHeight()) return;
        world.getBlockAt(x, y, z).setBlockData(data, false);
        changed.add(new BlockPos(x, y, z));
    }

    private static BlockData[] parse(String[] names) {
        return Arrays.stream(names).map(name -> Bukkit.createBlockData("minecraft:" + name)).toArray(BlockData[]::new);
    }

    /** One row of chunks at a time, because a tick may not take ten seconds. */
    private void load(int x) {
        for (int z = -5; z <= 5; z++) world.addPluginChunkTicket(x, z, this);
        getLogger().info("SEARCH_LOADED row=" + x);
    }

    private void build() {
        ground = parse(GROUND);
        objects = parse(OBJECTS);
        above = parse(ABOVE);
        final Random random = new Random(1);
        for (final int height : new int[] {lowest, FLOOR}) {
            floor = height;
            for (int x = 0; x < SIZE; x++) for (int z = 0; z < SIZE; z++) column(x, z, random);
        }

        final BlockData stone = Material.STONE.createBlockData(), glass = Material.GLASS.createBlockData(), fence = Material.OAK_FENCE.createBlockData();
        final BlockData barrel = Material.BARREL.createBlockData();
        for (int x = 0; x < SIZE; x++) for (int z = 0; z < SIZE; z++) set(VILLAGE + x, FLOOR, z, stone);
        for (int i = 0; i < 8; i++) {
            // In a boat, with a barrel right behind every other one.
            final Boat boat = world.spawn(new Location(world, VILLAGE + 3.5 + i * 3, FLOOR + 1, 3.2), org.bukkit.entity.boat.OakBoat.class);
            boat.addPassenger(villager("boat", VILLAGE + 3.5 + i * 3, 3.2));
            if (i % 2 == 0) set(VILLAGE + 3 + i * 3, FLOOR + 1, 4, barrel);
            // In a cell of one block.
            for (int y = 1; y <= 2; y++) for (int side = 0; side < 4; side++) {
                set(VILLAGE + 3 + i * 3 + (side == 0 ? 1 : side == 1 ? -1 : 0), FLOOR + y, 10 + (side == 2 ? 1 : side == 3 ? -1 : 0), glass);
            }
            if (i % 2 == 0) set(VILLAGE + 3 + i * 3, FLOOR + 1, 11, barrel);
            villager("cell", VILLAGE + 3.5 + i * 3, 10.5);
            villager("fenced", VILLAGE + 6.5 + i % 4 * 3, 20.5 + i / 4 * 3);
            villager("open", VILLAGE + 30.5 + i % 4 * 3, 30.5 + i / 4 * 3);
            set(VILLAGE + 28 + i * 2, FLOOR + 1, 44, barrel);
            set(VILLAGE + 28 + i * 2, FLOOR + 1, 40, Bukkit.createBlockData("minecraft:red_bed[part=foot,facing=south]"));
            set(VILLAGE + 28 + i * 2, FLOOR + 1, 41, Bukkit.createBlockData("minecraft:red_bed[part=head,facing=south]"));
        }
        for (int i = 0; i <= 14; i++) {
            for (int[] at : new int[][] {{4 + i, 18}, {4 + i, 32}, {4, 18 + i}, {18, 18 + i}}) set(VILLAGE + at[0], FLOOR + 1, at[1], fence);
        }
        set(VILLAGE + 40, FLOOR + 1, 25, Material.BELL.createBlockData());
        // For offered. A path to a barrel leads on top of it, so nothing may be above.
        set(VILLAGE + 20, FLOOR + 1, 15, barrel);
        world.setTime(1000);
        getLogger().info("SEARCH_BUILT villagers=" + world.getEntitiesByClass(Villager.class).size());
    }

    private Villager villager(String kind, double x, double z) {
        final Villager villager = world.spawn(new Location(world, x, FLOOR + 1, z), Villager.class);
        villager.setPersistent(true);
        villager.addScoreboardTag(kind);
        return villager;
    }

    private void column(int x, int z, Random random) {
        final int height = random.nextInt(6) == 0 ? 1 + random.nextInt(2) : random.nextInt(12) == 0 ? -1 - random.nextInt(3) : 0;
        for (int y = floor - 4; y <= floor + 7; y++) set(x, y, z, y < floor + height ? Material.STONE.createBlockData() : Material.AIR.createBlockData());
        set(x, floor + height, z, ground[random.nextInt(3) == 0 ? random.nextInt(ground.length) : 0]);
        if (random.nextInt(4) == 0) set(x, floor + height + 1, z, objects[random.nextInt(objects.length)]);
        if (random.nextInt(9) == 0) set(x, floor + height + 2, z, above[random.nextInt(above.length)]);
    }

    /** The class of the evaluator is not the plain one, so this uses the original code. */
    private static final class Original extends WalkNodeEvaluator {}

    /** The positions that an evaluator looks at. It forgets them when a search ends, so this keeps those of the last one. */
    private static final class Seen extends Int2ObjectOpenHashMap<Node> {
        private Int2ObjectMap<Node> last = Int2ObjectMaps.emptyMap();

        Seen(NodeEvaluator evaluator) throws ReflectiveOperationException {
            final Field field = NodeEvaluator.class.getDeclaredField("nodes");
            field.setAccessible(true);
            field.set(evaluator, this);
        }

        @Override
        public void clear() {
            if (!isEmpty()) last = new Int2ObjectOpenHashMap<>(this);
            super.clear();
        }

        void begin() {
            clear();
            last = Int2ObjectMaps.emptyMap();
        }

        Int2ObjectMap<Node> positions() {
            return isEmpty() ? last : this;
        }
    }

    /** How many objects of its last search an evaluator still holds. Every mob has one. */
    private static int kept(WalkNodeEvaluator evaluator, Seen seen) throws ReflectiveOperationException {
        final Field field = WalkNodeEvaluator.class.getDeclaredField("reusableNeighbors");
        field.setAccessible(true);
        int kept = seen.size();
        for (final Node node : (Node[]) field.get(evaluator)) if (node != null) kept++;
        return kept;
    }

    /** Whether the evaluator remembers what it saw. Only the plain class may. */
    private boolean remembers(WalkNodeEvaluator evaluator) throws ReflectiveOperationException {
        final Field field = WalkNodeEvaluator.class.getDeclaredField("search");
        field.setAccessible(true);
        final Mob mob = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
        evaluator.prepare(new PathNavigationRegion(level, BlockPos.ZERO, BlockPos.ZERO), mob);
        final boolean remembers = field.get(evaluator) != null;
        evaluator.done();
        if (field.get(evaluator) != null) throw new IllegalStateException("kept after the search");
        return remembers;
    }

    private BlockPos somewhere(boolean field, Random random) {
        if (field) return new BlockPos(random.nextInt(SIZE), floor + 1 + random.nextInt(random.nextInt(3) == 0 ? 5 : 1), random.nextInt(SIZE));
        return surface(random.nextInt(96) - 64, -random.nextInt(60) - 4);
    }

    private BlockPos surface(int x, int z) {
        return new BlockPos(x, world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1, z);
    }

    private Mob mob(BlockPos at, Random random) {
        final Mob mob = MOBS.get(random.nextInt(MOBS.size())).create(level, EntitySpawnReason.COMMAND);
        mob.setPos(at.getX() + 0.05 + random.nextDouble() * 0.9, at.getY(), at.getZ() + 0.05 + random.nextDouble() * 0.9);
        mob.setOnGround(random.nextInt(5) != 0);
        if (random.nextInt(6) == 0) mob.setBaby(true);
        // A step only counts from two blocks, which no mob has by default.
        if (random.nextInt(8) == 0) mob.getAttribute(Attributes.STEP_HEIGHT).setBaseValue(2 + random.nextInt(2));
        for (int i = random.nextInt(4); i > 0; i--) {
            mob.setPathfindingMalus(PathType.values()[random.nextInt(PathType.values().length)], new float[] {-1, 0, 0, 4, 8, 16}[random.nextInt(6)]);
        }
        if (random.nextInt(12) == 0) {
            final Mob strider = EntityTypes.STRIDER.create(level, EntitySpawnReason.COMMAND);
            strider.setPos(mob.position());
            mob.startRiding(strider, true, false);
        }
        return mob;
    }

    private void paths(int searches, Random random) throws ReflectiveOperationException {
        final WalkNodeEvaluator[] evaluators = {new WalkNodeEvaluator(), new Original()};
        final Seen[] seen = {new Seen(evaluators[0]), new Seen(evaluators[1])};
        // Each kind has its own cache of block types, so neither sees what the other one left there.
        final Field field = ServerLevel.class.getDeclaredField("pathTypesByPosCache");
        field.setAccessible(true);
        final Object shared = field.get(level);
        level.getWorldBorder().setCenter(SIZE / 2.0, SIZE / 2.0);
        caches[0] = new PathTypeCache();
        caches[1] = new PathTypeCache();
        final long[] nanos = new long[2];
        final Path[] found = new Path[2];
        long positions = 0;
        int differences = 0, reached = 0, kept = 0;
        String first = "";
        for (int i = 0; i < searches; i++) {
            changed.clear();
            floor = random.nextInt(4) == 0 ? lowest : FLOOR;
            for (int n = 0; n < 3; n++) column(random.nextInt(SIZE), random.nextInt(SIZE), random);
            final boolean obstacles = random.nextInt(5) != 0;
            if (!obstacles) {
                final BlockPos at = somewhere(false, random);
                set(at.getX(), at.getY(), at.getZ(), objects[random.nextInt(objects.length)]);
            }
            // A few searches cross more than 128 blocks.
            final boolean far = random.nextInt(50) == 0;
            final Mob mob = mob(far ? surface(-70, -40) : somewhere(obstacles, random), random);
            final int length = far ? 210 : new int[] {16, 32, 48}[random.nextInt(3)], reach = random.nextInt(3);
            final Set<BlockPos> targets = new HashSet<>();
            for (int n = random.nextInt(5); n >= 0; n--) targets.add(far ? surface(120 + n, -40) : somewhere(obstacles, random));
            final int flags = random.nextInt(16);
            for (final WalkNodeEvaluator evaluator : evaluators) {
                evaluator.setCanFloat((flags & 1) != 0);
                evaluator.setCanOpenDoors((flags & 2) != 0);
                evaluator.setCanPassDoors((flags & 4) != 0);
                evaluator.setCanWalkOverFences((flags & 8) != 0);
            }
            // The border of the world runs through the field in some searches.
            if (i % 8 == 0) level.getWorldBorder().setSize(12 + random.nextInt(36));
            for (int turn = 0; turn < 2; turn++) {
                final int which = (i + turn) % 2;
                final BlockPos from = mob.blockPosition();
                changed.forEach(caches[which]::invalidate);
                field.set(level, caches[which]);
                seen[which].begin();
                final long start = System.nanoTime();
                found[which] = new PathFinder(evaluators[which], length * 16).findPath(new PathNavigationRegion(level,
                    from.offset(-length - 8, -length - 8, -length - 8), from.offset(length + 8, length + 8, length + 8)), mob, targets, length, reach, 1.0F);
                nanos[which] += System.nanoTime() - start;
                kept += kept(evaluators[which], seen[which]);
            }
            field.set(level, shared);
            if (i % 8 == 0) level.getWorldBorder().setSize(5.9999968E7);
            final Int2ObjectMap<Node> fast = seen[0].positions(), original = seen[1].positions();
            positions += original.size();
            String wrong = found[0] == null || found[1] == null ? (found[0] == found[1] ? null : "path") : same(found[0], found[1]);
            if (fast.size() != original.size()) wrong = "looked at " + fast.size() + " instead of " + original.size() + " positions";
            for (final Int2ObjectMap.Entry<Node> entry : original.int2ObjectEntrySet()) {
                final Node other = fast.get(entry.getIntKey());
                if (other == null || !same(other, entry.getValue())) wrong = entry.getValue() + " is " + (other == null ? "missing" : other.type + " instead of " + entry.getValue().type);
            }
            if (found[1] != null && found[1].canReach()) reached++;
            if (wrong != null && differences++ == 0) first = " first: " + mob.getType() + " at " + mob.blockPosition() + ", " + wrong;
        }
        getLogger().info("SEARCH_PATHS remembers=" + (remembers(evaluators[0]) ? 1 : 0) + " others=" + (remembers(evaluators[1])
            || remembers(new AmphibiousNodeEvaluator(false)) || remembers(new FlyNodeEvaluator()) ? 1 : 0) + " searches=" + searches + " positions=" + positions + " reached=" + reached + " different=" + differences + " kept=" + kept
            + " fastMicros=" + nanos[0] / searches / 1000 + " originalMicros=" + nanos[1] / searches / 1000 + first);
    }

    private static boolean same(Node a, Node b) {
        return a.x == b.x && a.y == b.y && a.z == b.z && a.type == b.type && a.costMalus == b.costMalus && a.g == b.g && a.h == b.h && a.f == b.f
            && a.closed == b.closed && a.heapIdx == b.heapIdx && a.walkedDistance == b.walkedDistance
            && (a.cameFrom == null ? b.cameFrom == null : a.cameFrom.equals(b.cameFrom));
    }

    private static String same(Path a, Path b) {
        return a.sameAs(b) && a.canReach() == b.canReach() && a.getTarget().equals(b.getTarget()) && a.getDistToTarget() == b.getDistToTarget() ? null : "path";
    }

    private void sites(int searches, Random random) {
        final PoiManager sites = level.getPoiManager();
        final List<String> names = List.copyOf(SITES.keySet());
        // Among more sites than wanted, the original search does not always return the nearest ones. That is counted as other.
        int differences = 0, other = 0, empty = 0, tests = 0;
        String first = "";
        final List<BlockPos> taken = new ArrayList<>();
        for (int i = 0; i < searches; i++) {
            final String name = names.get(random.nextInt(names.size()));
            final int range = new int[] {48, 48, 16, 5}[random.nextInt(4)], most = random.nextInt(5) == 0 ? 1 : 5;
            final boolean beside = random.nextInt(4) == 0;
            final BlockPos at = beside ? new BlockPos(VILLAGE + 24 + random.nextInt(3), FLOOR + 1, 40 + random.nextInt(5))
                : new BlockPos(random.nextInt(VILLAGE + SIZE + 16) - 16, FLOOR - 8 + random.nextInt(16), random.nextInt(SIZE + 32) - 16);
            if (beside) {
                // Beside a few beds and barrels, where either all beds or all barrels are taken.
                taken.forEach(sites::release);
                taken.clear();
                final var full = SITES.get(random.nextBoolean() ? "home" : "fisherman");
                for (int n = 0; n < 3; n++) sites.take(full, (type, pos) -> true, new BlockPos(VILLAGE + 27, FLOOR + 1, 42), 6).ifPresent(taken::add);
            }
            final PoiManager.Occupancy occupancy = PoiManager.Occupancy.values()[random.nextInt(3)];
            if (random.nextInt(4) == 0) {
                // A site that comes or goes right before the search.
                final BlockPos changed = new BlockPos(VILLAGE + 41 + random.nextInt(7), FLOOR + 1, 20 + random.nextInt(8));
                set(changed.getX(), changed.getY(), changed.getZ(), (random.nextBoolean() ? Material.BARREL : Material.AIR).createBlockData());
            }
            final List<PoiRecord> all = sites.getInSquare(SITES.get(name), at, range, occupancy).toList();
            final double[] wanted = all.stream().mapToDouble(site -> site.getPos().distSqr(at)).filter(d -> d <= (double) range * range).sorted().limit(most).toArray();
            final int[] asked = {0};
            final List<Pair<Holder<PoiType>, BlockPos>> found = new ArrayList<>();
            PoiAccess.findNearestPoiPositions(sites, SITES.get(name), pos -> ++asked[0] > 0, at, range, (double) range * range, occupancy, true, most, found);
            final double[] given = found.stream().mapToDouble(site -> site.getSecond().distSqr(at)).sorted().toArray();
            if (wanted.length == 0) empty++;
            tests += asked[0];
            if (!Arrays.equals(wanted, given)) other++;
            if (wanted.length != given.length && differences++ == 0) {
                first = " first: " + name + " within " + range + " of " + at + " " + occupancy + ": " + Arrays.toString(given) + " instead of " + Arrays.toString(wanted);
            }
        }
        taken.forEach(sites::release);
        getLogger().info("SEARCH_SITES searches=" + searches + " empty=" + empty + " asked=" + tests + " other=" + other + " different=" + differences + first);
    }

    private boolean loaded(int x, int z) {
        return ((ChunkSystemServerLevel) level).moonrise$getChunkTaskScheduler().chunkHolderManager.getPoiChunkIfLoaded(x, z, true) != null;
    }

    private void loads() {
        int before = 0, wrong = 0, near = 0, again = 0;
        for (int i = 1; i <= 6; i++) {
            // Every second search is two chunks away from the last one, so it starts with chunks that are loaded.
            final boolean second = i % 2 == 0;
            final int place = 5000 * ((i + 1) / 2);
            final BlockPos last = new BlockPos(place + 5, 70, place + 11), at = second ? last.offset(32, 0, 32) : last;
            final int centerX = at.getX() >> 4, centerZ = at.getZ() >> 4;
            for (int n = 0; n < 169; n++) if (loaded(centerX - 6 + n % 13, centerZ - 6 + n / 13)) { if (second) again++; else before++; }
            PoiAccess.findNearestPoiPositions(level.getPoiManager(), SITES.get("home"), pos -> true, at, 48, 48 * 48, PoiManager.Occupancy.HAS_SPACE, true, 5, new ArrayList<>());
            for (int n = 0; n < 169; n++) {
                final int x = centerX - 6 + n % 13, z = centerZ - 6 + n / 13;
                final boolean wanted = near(x, z, at) || second && near(x, z, last);
                if (wanted) near++;
                if (loaded(x, z) != wanted) wrong++;
            }
        }
        getLogger().info("SEARCH_LOADS before=" + before + " again=" + again + " wanted=" + near + " wrong=" + wrong);
    }

    private static boolean near(int x, int z, BlockPos at) {
        final double dx = Math.max(0, Math.max((x << 4) - at.getX(), at.getX() - (x << 4 | 15))), dz = Math.max(0, Math.max((z << 4) - at.getZ(), at.getZ() - (z << 4 | 15)));
        return dx * dx + dz * dz <= 48 * 48;
    }

    private void spinOriginal(long millis) {
        spin(new Original(), millis);
    }

    private void spinFast(long millis) {
        spin(new WalkNodeEvaluator(), millis);
    }

    private void spin(WalkNodeEvaluator evaluator, long millis) {
        final Set<BlockPos> targets = new HashSet<>();
        for (int n = 0; n < 5; n++) targets.add(new BlockPos(VILLAGE + 28 + n * 2, FLOOR + 1, 44));
        final Mob mob = ((CraftVillager) world.getEntitiesByClass(Villager.class).stream().filter(v -> v.getScoreboardTags().contains("fenced")).findFirst().orElseThrow()).getHandle();
        final BlockPos from = mob.blockPosition();
        final long end = System.nanoTime() + millis * 1_000_000;
        int searches = 0;
        for (; System.nanoTime() < end; searches++) {
            new PathFinder(evaluator, 768).findPath(new PathNavigationRegion(level, from.offset(-56, -56, -56), from.offset(56, 56, 56)), mob, targets, 48, 1, 1.0F);
        }
        getLogger().info("SEARCH_SPIN micros=" + millis * 1000 / Math.max(1, searches));
    }

    /** Something else for the caches of the CPU, as between two searches on a busy server. */
    private final int[] other = new int[4 << 20];
    private int sum;

    private void time(int rounds) {
        final WalkNodeEvaluator[] evaluators = {new WalkNodeEvaluator(), new Original()};
        final Set<BlockPos> behind = new HashSet<>(), above = Set.of(new BlockPos(VILLAGE + 24, FLOOR + 12, 24));
        for (int n = 0; n < 5; n++) behind.add(new BlockPos(VILLAGE + 28 + n * 2, FLOOR + 1, 44));
        final StringBuilder out = new StringBuilder("SEARCH_TIME");
        for (final String kind : List.of("fenced", "wide", "cold")) {
            final Set<BlockPos> targets = kind.equals("fenced") ? behind : above;
            final List<Villager> all = world.getEntitiesByClass(Villager.class).stream().filter(v -> v.getScoreboardTags().contains(kind.equals("fenced") ? kind : "open")).toList();
            final long[][] nanos = new long[2][rounds];
            for (int i = 0; i < rounds; i++) {
                final Mob mob = ((CraftVillager) all.get(i / 2 % all.size())).getHandle();
                for (int turn = 0; turn < 2; turn++) {
                    final int which = (i + turn) % 2;
                    if (kind.equals("cold")) for (int n = 0; n < other.length; n += 16) sum += other[n]++;
                    final BlockPos from = mob.blockPosition();
                    final long start = System.nanoTime();
                    new PathFinder(evaluators[which], 768).findPath(new PathNavigationRegion(level, from.offset(-56, -56, -56), from.offset(56, 56, 56)), mob, targets, 48, 1, 1.0F);
                    nanos[which][i] = System.nanoTime() - start;
                }
            }
            for (final long[] list : nanos) Arrays.sort(list);
            out.append(' ').append(kind).append("Fast=").append(nanos[0][rounds / 2] / 1000).append(' ').append(kind).append("Original=").append(nanos[1][rounds / 2] / 1000);
        }
        final long[] nanos = new long[rounds];
        final BlockPos at = new BlockPos(VILLAGE + 8, FLOOR + 1, 24);
        for (int i = 0; i < rounds; i++) {
            final long start = System.nanoTime();
            PoiAccess.findNearestPoiPositions(level.getPoiManager(), SITES.get("none"), pos -> true, at, 48, 48 * 48, PoiManager.Occupancy.HAS_SPACE, true, 5, new ArrayList<>());
            nanos[i] = System.nanoTime() - start;
        }
        Arrays.sort(nanos);
        getLogger().info(out + " emptySitesTenths=" + nanos[rounds / 2] / 100);
    }

    private final List<Zombie> zombies = new ArrayList<>();
    private final List<Double> ticks = new ArrayList<>();
    private Villager chased;
    private long walking;

    private void horde(int size) {
        if (size > 0) {
            final Random random = new Random(3);
            world.setTime(18000);
            chased = world.spawn(circle(0), Villager.class);
            chased.setAI(false);
            for (int i = 0; i < size; i++) {
                final BlockPos at = surface(random.nextInt(60) - 60, -random.nextInt(60) - 10);
                final Zombie zombie = world.spawn(new Location(world, at.getX() + 0.5, at.getY(), at.getZ() + 0.5), Zombie.class);
                zombie.setPersistent(true);
                zombie.setShouldBurnInDay(false);
                zombie.setInvulnerable(true);
                zombies.add(zombie);
            }
            Bukkit.getPluginManager().registerEvents(this, this);
            getLogger().info("SEARCH_HORDE started=" + size);
            return;
        }
        HandlerList.unregisterAll((Listener) this);
        final double[] sorted = ticks.stream().skip(ticks.size() / 3).mapToDouble(Double::doubleValue).sorted().toArray();
        final long near = zombies.stream().filter(zombie -> zombie.getLocation().distance(chased.getLocation()) < 6).count();
        getLogger().info("SEARCH_HORDE ticks=" + sorted.length + " meanMicros=" + (long) (Arrays.stream(sorted).average().orElse(0) * 1000)
            + " p99Micros=" + (long) (sorted[sorted.length * 99 / 100] * 1000) + " near=" + near + " walking=" + walking / Math.max(1, ticks.size()));
        zombies.forEach(Zombie::remove);
        zombies.clear();
        ticks.clear();
        walking = 0;
        chased.remove();
    }

    private Location circle(int tick) {
        final double angle = tick * 0.012;
        final int x = (int) Math.floor(-30 + 18 * Math.cos(angle)), z = (int) Math.floor(-40 + 18 * Math.sin(angle));
        return new Location(world, -30 + 18 * Math.cos(angle), surface(x, z).getY(), -40 + 18 * Math.sin(angle));
    }

    /** Zombies ignore an invulnerable target. */
    @EventHandler public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() == chased) event.setCancelled(true);
    }

    @EventHandler public void onTick(ServerTickEndEvent event) {
        ticks.add(event.getTickDuration());
        chased.teleport(circle(ticks.size()));
        for (final Zombie zombie : zombies) {
            if (zombie.getTarget() != chased) zombie.setTarget(chased);
            if (zombie.getPathfinder().hasPath()) walking++;
        }
    }

    private void offered() throws ReflectiveOperationException {
        final var canReach = YieldJobSite.class.getDeclaredMethod("canReachPos", PathfinderMob.class, BlockPos.class, PoiType.class);
        canReach.setAccessible(true);
        final BlockPos barrel = new BlockPos(VILLAGE + 20, FLOOR + 1, 15);
        final PoiType type = level.getPoiManager().getType(barrel).orElseThrow().value();
        final StringBuilder out = new StringBuilder("SEARCH_OFFERED");
        for (final String kind : List.of("boat", "open")) {
            int able = 0, offered = 0, walking = 0, reached = 0;
            for (final Villager villager : world.getEntitiesByClass(Villager.class)) {
                if (!villager.getScoreboardTags().contains(kind)) continue;
                final Mob mob = ((CraftVillager) villager).getHandle();
                mob.getNavigation().stop();
                // As in the navigation: a villager that jumps, for example on a bed, finds no path until it lands.
                if (mob.onGround() || mob.isInLiquid() || mob.isPassenger()) able++;
                if ((boolean) canReach.invoke(null, mob, barrel, type)) offered++;
                // On its way to the barrel, this is no site within reach.
                final Path path = mob.getNavigation().createPath(Set.of(barrel), 1);
                if (path == null || path.isDone() || mob.blockPosition().distManhattan(barrel) < 4 || !mob.getNavigation().moveTo(path, 0.5)) continue;
                walking++;
                final Path near = mob.getNavigation().createPathInReach(Set.of(barrel), 1);
                if (near != null && near.canReach()) reached++;
                mob.getNavigation().stop();
            }
            out.append(' ').append(kind).append("Able=").append(able);
            out.append(' ').append(kind).append("Offered=").append(offered).append(' ').append(kind).append("Walking=").append(walking).append(' ').append(kind).append("Reached=").append(reached);
        }
        getLogger().info(out.toString());
    }

    private void villagers() {
        final Map<String, int[]> counts = new TreeMap<>();
        for (final Villager villager : world.getEntitiesByClass(Villager.class)) {
            final int[] count = counts.computeIfAbsent(villager.getScoreboardTags().stream().findFirst().orElse("wild"), kind -> new int[5]);
            final var brain = ((CraftVillager) villager).getHandle().getBrain();
            count[0]++;
            if (brain.hasMemoryValue(MemoryModuleType.JOB_SITE)) count[1]++;
            if (brain.hasMemoryValue(MemoryModuleType.HOME)) count[2]++;
            if (brain.hasMemoryValue(MemoryModuleType.MEETING_POINT)) count[3]++;
            // A job that it has or wants, but that is not beside it.
            for (final var memory : List.of(MemoryModuleType.JOB_SITE, MemoryModuleType.POTENTIAL_JOB_SITE)) {
                if (brain.getMemory(memory).filter(site -> site.pos().distToCenterSqr(villager.getX(), villager.getY(), villager.getZ()) > 9).isPresent()) count[4]++;
            }
        }
        final StringBuilder out = new StringBuilder("SEARCH_VILLAGERS");
        counts.forEach((kind, count) -> out.append(' ').append(kind).append("=1").append(' ').append(kind).append("Total=").append(count[0]).append(' ').append(kind).append("Jobs=").append(count[1])
            .append(' ').append(kind).append("Homes=").append(count[2]).append(' ').append(kind).append("Meetings=").append(count[3])
            .append(' ').append(kind).append("Far=").append(count[4]));
        getLogger().info(out.toString());
    }
}
