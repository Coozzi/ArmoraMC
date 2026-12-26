import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.IdMapper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** Changes many section containers at random and compares each with an array of its own. A change of one must never show up in another. */
public final class SectionDataChecks {
    private static final Object[] VALUES = new Object[1200];
    private static final IdMapper<Object> IDS = new IdMapper<>();

    private record Pair(PalettedContainer<Object> container, Object[] model) {
        void compare(final String when) {
            for (int i = 0; i < this.model.length; i++) {
                if (this.container.get(i) != this.model[i]) throw new AssertionError(when + ": place " + i + " has " + this.container.get(i) + " instead of " + this.model[i]);
            }
        }
    }

    private static Pair filled(final Strategy<Object> strategy, final Object value, final Object[] presets) {
        final Object[] model = new Object[strategy.entryCount()];
        Arrays.fill(model, value);
        return new Pair(new PalettedContainer<>(value, strategy, presets), model);
    }

    private static Pair next(final Pair pair, final Strategy<Object> strategy, final Random random, final Object[] kinds, final Pair other) {
        final PalettedContainer<Object> container = pair.container;
        switch (random.nextInt(30)) {
            case 0, 1 -> {
                return new Pair(container.copy(), pair.model.clone());
            }
            case 2 -> {
                final Object[] same = new Object[pair.model.length];
                Arrays.fill(same, container.data.palette().valueFor(0));
                return new Pair(container.recreate(), same);
            }
            case 3 -> {
                return filled(strategy, kinds[random.nextInt(kinds.length)], random.nextInt(4) == 0 ? new Object[] {VALUES[0], VALUES[1], VALUES[2]} : null);
            }
            case 4 -> {
                // What a client would do with the bytes of another section.
                final FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
                other.container.write(buffer);
                if (buffer.readableBytes() != other.container.getSerializedSize()) throw new AssertionError("the announced size is wrong");
                container.read(buffer);
                System.arraycopy(other.model, 0, pair.model, 0, pair.model.length);
                return pair;
            }
            case 5, 6 -> {
                final var packed = other.container.pack(strategy);
                return new Pair(PalettedContainer.unpack(strategy, packed, VALUES[0], random.nextInt(4) == 0 ? new Object[] {VALUES[0], VALUES[1], VALUES[2]} : null).getOrThrow(), other.model.clone());
            }
            default -> {
                final int side = pair.model.length == 4096 ? 16 : 4;
                final boolean everywhere = random.nextInt(12) == 0;
                final Object all = kinds[random.nextInt(kinds.length)];
                for (int i = everywhere ? pair.model.length : random.nextInt(40); i > 0; i--) {
                    final int place = everywhere ? i - 1 : random.nextInt(pair.model.length);
                    final Object value = everywhere ? all : kinds[random.nextInt(kinds.length)];
                    final int x = place % side, z = place / side % side, y = place / side / side;
                    switch (random.nextInt(4)) {
                        case 0 -> container.set(place, value);
                        case 1 -> container.set(x, y, z, value);
                        case 2 -> {
                            if (container.getAndSet(x, y, z, value) != pair.model[place]) throw new AssertionError("wrong old value");
                        }
                        default -> {
                            if (container.getAndSetUnchecked(x, y, z, value) != pair.model[place]) throw new AssertionError("wrong old value");
                        }
                    }
                    pair.model[place] = value;
                }
                return pair;
            }
        }
    }

    private static int run(final Strategy<Object> strategy, final Random random, final int rounds, final int steps) {
        final Set<Object> single = Collections.newSetFromMap(new IdentityHashMap<>());
        int singles = 0;
        for (int round = 0; round < rounds; round++) {
            final Object[] kinds = new Object[1 + random.nextInt(random.nextBoolean() ? 4 : 400)];
            for (int i = 0; i < kinds.length; i++) kinds[i] = VALUES[random.nextInt(random.nextBoolean() ? 8 : VALUES.length)];
            final List<Pair> pairs = new ArrayList<>();
            for (int i = 0; i < 12; i++) pairs.add(filled(strategy, kinds[random.nextInt(kinds.length)], null));
            for (int step = 0; step < steps; step++) {
                final int place = random.nextInt(pairs.size());
                pairs.set(random.nextInt(4) == 0 ? random.nextInt(pairs.size()) : place, next(pairs.get(place), strategy, random, kinds, pairs.get(random.nextInt(pairs.size()))));
                if (step % 8 == 0) for (final Pair pair : pairs) pair.compare("round " + round + ", step " + step);
            }
            for (final Pair pair : pairs) {
                pair.compare("end of round " + round);
                if (pair.container.data.storage().getBits() == 0) {
                    singles++;
                    single.add(pair.container.data);
                }
            }
        }
        System.out.println("  containers with one value at the end of a round: " + singles + ", with " + single.size() + " different data objects");
        return rounds * steps;
    }

    public static void main(final String[] args) throws Exception {
        Arrays.setAll(VALUES, i -> "value " + i);
        for (final Object value : VALUES) IDS.add(value);
        final int rounds = Integer.parseInt(args[0]);
        System.out.println("ok " + run(Strategy.createForBiomes(IDS), new Random(4), rounds * 20, 200) + " random changes of biomes");
        System.out.println("ok " + run(Strategy.createForBlockStates(IDS), new Random(5), rounds, 200) + " random changes of blocks");
        // Many threads ask for the same values for the first time.
        for (int round = 0; round < 200; round++) {
            final Strategy<Object> strategy = Strategy.createForBiomes(IDS);
            final Thread[] threads = new Thread[4];
            final Throwable[] failed = new Throwable[1];
            for (int t = 0; t < threads.length; t++) (threads[t] = new Thread(() -> {
                try {
                    for (int i = 0; i < 300; i++) if (new PalettedContainer<>(VALUES[i], strategy).get(i & 63) != VALUES[i]) throw new AssertionError("another value");
                } catch (final Throwable e) {
                    failed[0] = e;
                }
            })).start();
            for (final Thread thread : threads) thread.join();
            if (failed[0] != null) throw new AssertionError(failed[0]);
        }
        System.out.println("ok 200 rounds with four threads");
        System.out.println("PASS");
    }
}
