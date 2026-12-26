import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.starlight.chunk.StarlightChunk;
import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import ca.spottedleaf.moonrise.patches.starlight.light.StarLightEngine;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.BinaryHeap;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.Target;

/** Height maps, light arrays and path searches that keep fewer objects must give the same answers as before. */
public final class ChunkPartChecks {
    private static final int[] HEIGHTS = {16, 32, 48, 128, 240, 256, 368, 384, 496, 512, 1008, 1024, 2032, 2048, 4064};
    private static PalettedContainerFactory factory;

    private static void check(final boolean ok, final String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static ProtoChunk chunk(final int minY, final int height) {
        return new ProtoChunk(new ChunkPos(3, -7), UpgradeData.EMPTY, LevelHeightAccessor.create(minY, height), factory, null);
    }

    /** The packed form is made from the heights each time. {@link SimpleBitStorage}, which kept it before, is the model. */
    private static int heights() {
        final Random random = new Random(26);
        int compared = 0;
        for (final int height : HEIGHTS) {
            for (final int minY : new int[] {-2032, -64, 0, 16}) {
                if (minY + height > 2032) continue;
                final ProtoChunk chunk = chunk(minY, height);
                for (final Heightmap.Types type : Heightmap.Types.values()) {
                    final Heightmap map = new Heightmap(chunk, type);
                    final int bits = Mth.ceillog2(height + 1);
                    long[] before = new SimpleBitStorage(bits, 256).getRaw();
                    check(Arrays.equals(before, map.getRawData()), "a new height map is not empty at height " + height);
                    for (int round = 0; round < 20; round++) {
                        final SimpleBitStorage model = new SimpleBitStorage(bits, 256);
                        for (int i = 0; i < 256; i++) model.set(i, round == 0 ? height : random.nextInt(height + 1));
                        final long[] data = model.getRaw().clone();
                        map.setRawData(chunk, type, data);
                        final long[] raw = map.getRawData();
                        check(Arrays.equals(model.getRaw(), raw), "other packed heights at height " + height);
                        check(raw != map.getRawData() && raw != data, "the packed heights are shared");
                        for (int i = 0; i < 256; i++) {
                            check(map.getFirstAvailable(i & 15, i >> 4) == model.get(i) + minY, "another height at height " + height);
                            check(map.getHighestTaken(i & 15, i >> 4) == model.get(i) + minY - 1, "another highest block at height " + height);
                        }
                        // Data of another length is refused, and an empty chunk gives nothing to replace it with.
                        map.setRawData(chunk, type, new long[raw.length + 1]);
                        map.setRawData(chunk, type, new long[raw.length - 1]);
                        check(Arrays.equals(raw, map.getRawData()), "data of a wrong length was used");
                        // What a chunk save or a packet got must not change any more, and it must not reach back.
                        Arrays.fill(raw, -1L);
                        check(Arrays.equals(model.getRaw(), map.getRawData()), "a change in the packed heights reached the height map");
                        before = map.getRawData();
                        compared++;
                    }
                    final long[] kept = before.clone();
                    map.setRawData(chunk, type, new long[kept.length]);
                    check(Arrays.equals(kept, before), "a saved height map changed later");
                }
            }
        }
        return compared;
    }

    /** Blocks come and go in a chunk. Its height maps must always say what a look at every column says. */
    private static int columns() {
        final Random random = new Random(63);
        final BlockState[] states = {Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(), Blocks.WATER.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState(), Blocks.TORCH.defaultBlockState(), Blocks.CAVE_AIR.defaultBlockState()};
        int compared = 0;
        for (int world = 0; world < 6; world++) {
            final int minY = world % 2 == 0 ? -64 : 0, height = world % 2 == 0 ? 384 : 256;
            final ProtoChunk chunk = chunk(minY, height);
            chunk.setPersistedStatus(world < 3 ? net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES : net.minecraft.world.level.chunk.status.ChunkStatus.FEATURES);
            final BlockState[][] model = new BlockState[256][height];
            for (final BlockState[] column : model) Arrays.fill(column, states[0]);
            for (int step = 0; step < 6000; step++) {
                final int x = random.nextInt(16), z = random.nextInt(16), y = random.nextInt(4) == 0 ? height - 1 - random.nextInt(3) : random.nextInt(40);
                final BlockState state = states[random.nextInt(states.length)];
                chunk.setBlockState(new BlockPos(48 + x, minY + y, -112 + z), state, 0);
                model[x | z << 4][y] = state;
                if (step % 200 != 199) continue;
                // Saved heights of a world with another height do not fit. The chunk must then look at its blocks.
                if (step % 1000 == 999) for (final var entry : chunk.getHeightmaps()) {
                    chunk.setHeightmap(entry.getKey(), new long[entry.getValue().getRawData().length]);
                    chunk.setHeightmap(entry.getKey(), new long[1 + random.nextInt(3)]);
                }
                for (final var entry : chunk.getHeightmaps()) {
                    final int bits = Mth.ceillog2(height + 1);
                    final SimpleBitStorage expected = new SimpleBitStorage(bits, 256);
                    for (int i = 0; i < 256; i++) {
                        int top = height;
                        while (top > 0 && !entry.getKey().isOpaque().test(model[i][top - 1])) top--;
                        expected.set(i, top);
                        check(entry.getValue().getFirstAvailable(i & 15, i >> 4) == top + minY, entry.getKey() + " has a wrong height");
                    }
                    check(Arrays.equals(expected.getRaw(), entry.getValue().getRawData()), entry.getKey() + " has other packed heights");
                    compared++;
                }
            }
            check(chunk.getHeightmaps().size() >= 2, "no height maps in the chunk");
        }
        return compared;
    }

    private static Field field(final Class<?> type, final String name) throws ReflectiveOperationException {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** The empty arrays are created on demand, and they never replace those of the light engine. */
    private static int light(final boolean lean) throws Exception {
        for (final int height : HEIGHTS) {
            final ProtoChunk chunk = chunk(-64 + (height > 2048 ? -1952 : 0), height);
            final StarlightChunk light = (StarlightChunk)chunk;
            for (final String name : new String[] {"blockNibbles", "skyNibbles"}) {
                final Field field = field(net.minecraft.world.level.chunk.ChunkAccess.class, name);
                if (lean) check(field.get(chunk) == null, "a new chunk has light arrays already");
                final boolean sky = name.startsWith("sky");
                final SWMRNibbleArray[] first = sky ? light.starlight$getSkyNibbles() : light.starlight$getBlockNibbles();
                check(first.length == WorldUtil.getTotalLightSections(chunk), "wrong number of light arrays");
                check(first == (sky ? light.starlight$getSkyNibbles() : light.starlight$getBlockNibbles()), "another array at the second call");
                check(first == field.get(chunk), "the chunk does not keep the array");
                final Map<Object, Object> seen = new IdentityHashMap<>();
                for (final SWMRNibbleArray nibble : first) {
                    check(nibble.isNullNibbleVisible() && nibble.isNullNibbleUpdating() && nibble.getSaveState() == null, "the light of a new chunk is not empty");
                    check(seen.put(nibble, nibble) == null, "two sections share their light");
                }
                final SWMRNibbleArray[] engine = StarLightEngine.getFilledEmptyLight(chunk);
                if (sky) light.starlight$setSkyNibbles(engine); else light.starlight$setBlockNibbles(engine);
                check(engine == (sky ? light.starlight$getSkyNibbles() : light.starlight$getBlockNibbles()), "the arrays of the light engine are not used");
            }
            check(light.starlight$getSkyNibbles() != light.starlight$getBlockNibbles(), "sky and block light share an array");
        }
        // Three threads ask while the light engine sets its result. Everybody who asks later must get that.
        final int rounds = 60_000;
        final AtomicInteger lost = new AtomicInteger(), different = new AtomicInteger();
        final ProtoChunk[] chunks = new ProtoChunk[64];
        final SWMRNibbleArray[][] engines = new SWMRNibbleArray[64][];
        final CyclicBarrier barrier = new CyclicBarrier(4, () -> {
            for (int i = 0; i < 64; i++) {
                if (chunks[i] != null && ((StarlightChunk)chunks[i]).starlight$getSkyNibbles() != engines[i]) lost.incrementAndGet();
                chunks[i] = chunk(0, 64);
                engines[i] = StarLightEngine.getFilledEmptyLight(chunks[i]);
            }
        });
        final List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            final boolean engine = t == 0;
            final Thread thread = new Thread(() -> {
                try {
                    for (int round = 0; round < rounds / 64; round++) {
                        barrier.await();
                        for (int i = 0; i < 64; i++) {
                            final StarlightChunk light = (StarlightChunk)chunks[i];
                            if (engine) {
                                light.starlight$setSkyNibbles(engines[i]);
                                if (light.starlight$getSkyNibbles() != engines[i]) different.incrementAndGet();
                            } else if (light.starlight$getSkyNibbles().length != engines[i].length) {
                                different.incrementAndGet();
                            }
                        }
                    }
                    barrier.await();
                } catch (final Exception ex) {
                    different.incrementAndGet();
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (final Thread thread : threads) thread.join();
        check(lost.get() == 0 && different.get() == 0, "the light engine lost " + lost + " results, " + different + " wrong arrays");
        return rounds;
    }

    /** A plain labyrinth instead of a world, so a search needs no server. */
    private static final class Labyrinth extends NodeEvaluator {
        long seed;
        BlockPos start;
        int done;

        boolean open(final int x, final int y, final int z) {
            if (Math.abs(x) > 24 || Math.abs(z) > 24 || y < 0 || y > 2) return false;
            long mixed = (this.seed * 31 + x) * 0x9E3779B97F4A7C15L + (z * 131L + y) * 0xC2B2AE3D27D4EB4FL;
            mixed ^= mixed >>> 29;
            return (mixed & 3) != 0;
        }

        @Override
        public void prepare(final PathNavigationRegion level, final Mob entity) {
            this.nodes.clear();
        }

        @Override
        public void done() {
            super.done();
            this.done++;
        }

        @Override
        public Node getStart() {
            return this.getNode(this.start);
        }

        @Override
        public Target getTarget(final double x, final double y, final double z) {
            return this.getTargetNodeAt(x, y, z);
        }

        @Override
        public int getNeighbors(final Node[] neighbors, final Node pos) {
            int count = 0;
            for (int i = 0; i < 6; i++) {
                final int x = pos.x + (i == 0 ? 1 : i == 1 ? -1 : 0), y = pos.y + (i == 2 ? 1 : i == 3 ? -1 : 0), z = pos.z + (i == 4 ? 1 : i == 5 ? -1 : 0);
                if (!this.open(x, y, z)) continue;
                final Node node = this.getNode(x, y, z);
                node.costMalus = (x * 7 + z * 3 & 3) == 0 ? 2.0F : 0.0F;
                if (!node.closed) neighbors[count++] = node;
            }
            return count;
        }

        @Override
        public PathType getPathTypeOfMob(final PathfindingContext context, final int x, final int y, final int z, final Mob mob) {
            return PathType.WALKABLE;
        }

        @Override
        public PathType getPathType(final PathfindingContext context, final int x, final int y, final int z) {
            return PathType.WALKABLE;
        }

        int kept() {
            return this.nodes.size();
        }
    }

    private static String describe(final Path path) {
        if (path == null) return "none";
        final StringBuilder text = new StringBuilder(path.getTarget() + " " + path.canReach() + " " + path.getDistToTarget());
        for (int i = 0; i < path.getNodeCount(); i++) {
            final Node node = path.getNode(i);
            text.append(' ').append(node.x).append(',').append(node.y).append(',').append(node.z).append(',').append(node.g).append(',').append(node.f).append(',').append(node.walkedDistance);
        }
        return text.toString();
    }

    /** A mob searches again and again with the same objects. Each result must be the one of new objects, and no node may be left behind. */
    private static int searches(final boolean lean) throws ReflectiveOperationException {
        final Random random = new Random(59);
        final Labyrinth used = new Labyrinth();
        final PathFinder finder = new PathFinder(used, 400);
        final Field openSet = field(PathFinder.class, "openSet"), neighbors = field(PathFinder.class, "neighbors"), heap = field(BinaryHeap.class, "heap");
        int left = 0, reached = 0;
        final List<Path> paths = new ArrayList<>();
        final List<String> descriptions = new ArrayList<>();
        for (int i = 0; i < 4000; i++) {
            final Labyrinth fresh = new Labyrinth();
            fresh.seed = used.seed = random.nextInt(200);
            fresh.start = used.start = new BlockPos(random.nextInt(30) - 15, random.nextInt(3), random.nextInt(30) - 15);
            final Set<BlockPos> targets = random.nextInt(3) == 0
                ? Set.of(new BlockPos(random.nextInt(40) - 20, 1, random.nextInt(40) - 20))
                : new java.util.LinkedHashSet<>(List.of(new BlockPos(random.nextInt(40) - 20, 0, 5), new BlockPos(3, 2, random.nextInt(40) - 20)));
            final float length = 8 + random.nextInt(40);
            final int range = random.nextInt(2);
            final String expected = describe(new PathFinder(fresh, 400).findPath(null, null, targets, length, range, 1.0F));
            final Path path = finder.findPath(null, null, targets, length, range, 1.0F);
            check(expected.equals(describe(path)), "another path at search " + i + ": " + expected + " / " + describe(path));
            if (path != null && path.canReach()) reached++;
            left += used.kept();
            for (final Node node : (Node[])neighbors.get(finder)) if (node != null) left++;
            for (final Node node : (Node[])heap.get(openSet.get(finder))) if (node != null) left++;
            if (i % 40 == 0) {
                paths.add(path);
                descriptions.add(expected);
            }
        }
        check(used.done == 4000, "a search did not end");
        check(reached > 400 && reached < 3900, "only " + reached + " searches reach their target");
        if (lean) check(left == 0, left + " nodes are left behind"); else check(left > 0, "the former version leaves nodes behind, so this check does not see them");
        // Later searches must not change a path that a mob still follows.
        for (int i = 0; i < paths.size(); i++) check(descriptions.get(i).equals(describe(paths.get(i))), "an old path changed");
        return 4000;
    }

    private static int heap(final boolean lean) throws ReflectiveOperationException {
        final Random random = new Random(7);
        final BinaryHeap heap = new BinaryHeap();
        final Field array = field(BinaryHeap.class, "heap");
        for (int round = 0; round < 3000; round++) {
            final List<Float> costs = new ArrayList<>();
            for (int i = random.nextInt(400); i > 0; i--) {
                final Node node = new Node(i, 0, 0);
                node.f = random.nextInt(50);
                heap.insert(node);
                costs.add(node.f);
            }
            if (random.nextBoolean()) {
                Collections.sort(costs);
                for (final float cost : costs) check(heap.pop().f == cost, "nodes in a wrong order");
                check(heap.isEmpty(), "nodes are left");
            }
            heap.clear();
            check(heap.isEmpty() && heap.size() == 0 && heap.getHeap().length == 0, "not empty after clear");
            if (lean) for (final Node node : (Node[])array.get(heap)) check(node == null, "a cleared heap keeps a node");
        }
        return 3000;
    }

    public static void main(final String[] args) {
        // The server sends both streams through its log, which can lose the last lines at the end.
        final java.io.PrintStream out = System.out;
        try {
            out.println(run(args.length == 0));
        } catch (final Throwable ex) {
            ex.printStackTrace(out);
            out.flush();
            Runtime.getRuntime().halt(1);
        }
        out.flush();
        Runtime.getRuntime().halt(0);
    }

    /** With "former" the same checks run on the version before, except for those that count what is left. */
    private static String run(final boolean lean) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final var blocks = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        final BlockState air = Blocks.AIR.defaultBlockState();
        final Holder<Biome> biome = Holder.direct(null);
        final var biomes = new IdMapper<Holder<Biome>>();
        biomes.add(biome);
        factory = new PalettedContainerFactory(blocks, air, PalettedContainer.codecRW(BlockState.CODEC, blocks, air, null), Strategy.createForBiomes(biomes), biome, null, null);
        final long start = System.nanoTime();
        return "PASS " + (lean ? heights() + " height maps, " : "") + columns() + " height maps after changes, " + light(lean) + " chunks lit while others read, "
            + searches(lean) + " searches, " + heap(lean) + " heaps in " + (System.nanoTime() - start) / 1_000_000 + " ms" + (lean ? "" : ", former version");
    }
}
