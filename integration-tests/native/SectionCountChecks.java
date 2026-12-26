import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** Changes, copies and recounts sections at random. Their counters and lists of ticking blocks must match a plain walk over all 4,096 blocks. */
public final class SectionCountChecks {
    private static final String[] COUNTERS = {"nonEmptyBlockCount", "fluidCount", "tickingBlockCount", "tickingFluidCount"};

    /** The list has every ticking block after a recount. A copy starts with an empty one and follows the changes from there. */
    private record Pair(LevelChunkSection section, BlockState[] model, Set<Short> list) {
        void recounted() {
            this.list.clear();
            for (int i = 0; i < 4096; i++) if (this.model[i].isRandomlyTicking()) this.list.add((short) i);
        }

        void set(final int place, final BlockState state) {
            final BlockState old = this.section.setBlockState(place & 15, place >> 8, place >> 4 & 15, state, (place & 1) == 0);
            if (old != this.model[place]) throw new AssertionError("wrong old block");
            this.model[place] = state;
            if (old.isRandomlyTicking() && !state.isRandomlyTicking()) this.list.remove((short) place);
            if (!old.isRandomlyTicking() && state.isRandomlyTicking()) this.list.add((short) place);
        }

        void compare(final Field[] counters, final Field list) throws ReflectiveOperationException {
            final int[] expected = new int[4];
            for (int i = 0; i < 4096; i++) {
                final BlockState state = this.model[i];
                if (this.section.getBlockState(i & 15, i >> 8, i >> 4 & 15) != state) throw new AssertionError("wrong block");
                if (state.isAir()) continue;
                expected[0]++;
                if (!state.getFluidState().isEmpty()) expected[1]++;
                if (state.isRandomlyTicking()) expected[2]++;
                if (state.getFluidState().isRandomlyTicking()) expected[3]++;
            }
            for (int i = 0; i < 4; i++) {
                if (counters[i].getShort(this.section) != expected[i]) throw new AssertionError(COUNTERS[i] + " is " + counters[i].getShort(this.section) + " instead of " + expected[i]);
            }
            final Object found = list.get(this.section);
            final Set<Short> places = new HashSet<>();
            if (found instanceof ca.spottedleaf.moonrise.common.list.ShortList ticking) {
                for (int i = 0; i < ticking.size(); i++) places.add(ticking.getRaw(i));
                if (places.size() != ticking.size()) throw new AssertionError("a place is twice in the list");
            }
            if (!places.equals(this.list)) throw new AssertionError("the list has " + places.size() + " places instead of " + this.list.size());
        }
    }

    public static void main(final String[] args) throws ReflectiveOperationException {
        final var log = System.out;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field[] counters = new Field[4];
        for (int i = 0; i < 4; i++) (counters[i] = LevelChunkSection.class.getDeclaredField(COUNTERS[i])).setAccessible(true);
        final Field list = LevelChunkSection.class.getDeclaredField("tickingBlocks");
        list.setAccessible(true);
        final List<BlockState> all = new ArrayList<>();
        final List<BlockState> ticking = new ArrayList<>();
        for (final BlockState state : Block.BLOCK_STATE_REGISTRY) (state.isRandomlyTicking() ? ticking : all).add(state);
        final IdMapper<Holder<Biome>> ids = new IdMapper<>();
        final Holder<Biome> biome = Holder.direct(null);
        ids.add(biome);
        final Strategy<BlockState> blocks = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        final Strategy<Holder<Biome>> biomes = Strategy.createForBiomes(ids);
        final Random random = new Random(args.length > 1 ? Long.parseLong(args[1]) : 7);
        int compared = 0, withoutList = 0;
        for (int round = 0; round < Integer.parseInt(args[0]); round++) {
            final BlockState[] kinds = new BlockState[1 + random.nextInt(random.nextBoolean() ? 6 : 90)];
            Arrays.setAll(kinds, i -> switch (random.nextInt(4)) {
                case 0 -> Blocks.AIR.defaultBlockState();
                case 1 -> ticking.get(random.nextInt(ticking.size()));
                default -> all.get(random.nextInt(all.size()));
            });
            final Pair[] pairs = new Pair[4];
            for (int i = 0; i < 4; i++) {
                final BlockState first = random.nextInt(3) == 0 ? kinds[random.nextInt(kinds.length)] : Blocks.AIR.defaultBlockState();
                final BlockState[] model = new BlockState[4096];
                Arrays.fill(model, first);
                pairs[i] = new Pair(new LevelChunkSection(new PalettedContainer<>(first, blocks, null), new PalettedContainer<>(biome, biomes, null)), model, new HashSet<>());
                pairs[i].recounted();
            }
            for (int step = 0; step < 60; step++) {
                final Pair pair = pairs[random.nextInt(4)];
                switch (random.nextInt(12)) {
                    case 0, 1 -> {
                        pair.section.recalcBlockCounts();
                        pair.recounted();
                    }
                    case 2, 3 -> pairs[random.nextInt(4)] = new Pair(random.nextBoolean() ? pair.section.copy() : pair.section.armora$snapshot(), pair.model.clone(), new HashSet<>());
                    case 4 -> {
                        final BlockState state = kinds[random.nextInt(kinds.length)];
                        for (int i = 0; i < 4096; i++) pair.set(i, state);
                    }
                    case 5 -> {
                        // World generation and plugins write to the container and count afterwards.
                        for (int i = random.nextInt(300); i > 0; i--) {
                            final int place = random.nextInt(4096);
                            pair.model[place] = kinds[random.nextInt(kinds.length)];
                            pair.section.getStates().set(place, pair.model[place]);
                        }
                        pair.section.recalcBlockCounts();
                        pair.recounted();
                    }
                    default -> {
                        for (int i = random.nextInt(60); i > 0; i--) pair.set(random.nextInt(4096), kinds[random.nextInt(kinds.length)]);
                    }
                }
                if (step % 6 == 0) for (final Pair each : pairs) {
                    each.compare(counters, list);
                    compared++;
                    if (list.get(each.section) == null) withoutList++;
                }
            }
        }
        log.println("PASS " + compared + " comparisons, " + withoutList + " of them without a list");
        System.exit(0);
    }
}
