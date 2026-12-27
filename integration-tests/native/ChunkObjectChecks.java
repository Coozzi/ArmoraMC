import ca.spottedleaf.moonrise.common.list.ShortList;
import ca.spottedleaf.moonrise.patches.fast_palette.FastHashMapPalette;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.IdMapper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.VarInt;

/** Compares the palette of a section and the list of its ticking blocks with simple models after random operations. */
public final class ChunkObjectChecks {
    private static final Object[] VALUES = new Object[700];
    private static final IdMapper<Object> IDS = new IdMapper<>();

    private static void same(final Object expected, final Object found, final String what) {
        if (!expected.equals(found)) throw new AssertionError(what + ": expected " + expected + ", found " + found);
    }

    /** The palette as a plain list. A search returns the first place of a value. */
    private record Pair(int bits, List<Object> model, FastHashMapPalette<Object> palette) {
        static Pair of(final int bits, final List<Object> entries) {
            return new Pair(bits, new ArrayList<>(entries), FastHashMapPalette.create(bits, entries));
        }

        void idFor(final Object value) {
            int expected = this.model.indexOf(value);
            if (expected < 0 && this.model.size() < 1 << this.bits) {
                expected = this.model.size();
                this.model.add(value);
            } else if (expected < 0) {
                expected = -1000 - this.bits - 1;
            }
            same(expected, this.palette.idFor(value, (bits, last) -> last == value ? -1000 - bits : 0), "idFor");
        }

        void read(final Random random) {
            final int count = this.bits == 0 ? 1 : random.nextInt((1 << this.bits) + 1);
            final FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            if (this.bits != 0) buffer.writeVarInt(count);
            this.model.clear();
            for (int i = 0; i < count; i++) {
                final Object value = VALUES[random.nextInt(VALUES.length)];
                this.model.add(value);
                buffer.writeVarInt(IDS.getId(value));
            }
            this.palette.read(buffer, IDS);
            same(0, buffer.readableBytes(), "bytes left after reading");
        }

        void compare() {
            same(this.model.size(), this.palette.getSize(), "size");
            for (int i = 0; i < this.model.size(); i++) {
                if (this.model.get(i) != this.palette.valueFor(i) || this.model.get(i) != this.palette.directValueFor(i)) throw new AssertionError("value " + i);
            }
            for (final int id : new int[] {-1, this.model.size()}) {
                try {
                    this.palette.valueFor(id);
                } catch (final RuntimeException expected) {
                    continue;
                }
                throw new AssertionError("an id outside of the palette has a value");
            }
            if (this.bits == 0 && this.model.isEmpty()) return;
            final FriendlyByteBuf expected = new FriendlyByteBuf(Unpooled.buffer());
            if (this.bits != 0) expected.writeVarInt(this.model.size());
            this.model.forEach(value -> expected.writeVarInt(IDS.getId(value)));
            final FriendlyByteBuf found = new FriendlyByteBuf(Unpooled.buffer());
            this.palette.write(found, IDS);
            same(expected, found, "written bytes");
            same(expected.readableBytes(), this.palette.getSerializedSize(IDS), "announced size");
            final Object wanted = VALUES[(int) (System.nanoTime() & 255)];
            same(this.model.contains(wanted), this.palette.maybeHas(value -> value == wanted), "maybeHas");
        }
    }

    private static void palettes(final Random random, final int rounds) {
        for (int round = 0; round < rounds; round++) {
            final int bits = random.nextInt(9);
            final int range = 1 + random.nextInt(random.nextBoolean() ? 12 : VALUES.length);
            final List<Object> first = new ArrayList<>();
            for (int i = random.nextInt((1 << bits) + 1); i > 0; i--) first.add(VALUES[random.nextInt(range)]);
            final List<Pair> pairs = new ArrayList<>(List.of(Pair.of(bits, random.nextInt(3) == 0 ? List.of() : first)));
            for (int step = random.nextInt(200); step > 0; step--) {
                final Pair pair = pairs.get(random.nextInt(pairs.size()));
                switch (random.nextInt(40)) {
                    case 0 -> pair.read(random);
                    case 1 -> {
                        if (pairs.size() < 4) pairs.add(new Pair(bits, new ArrayList<>(pair.model), pair.palette.copy()));
                    }
                    case 2 -> pair.compare();
                    default -> pair.idFor(VALUES[random.nextInt(range)]);
                }
            }
            pairs.forEach(Pair::compare);
        }
    }

    /**
     * Another thread searches for entries that are already there, as the anti-xray code of Paper does with sections in use, while this thread adds more.
     * Both start at the same moment, because the first search is the interesting one.
     */
    private static void searches(final Random random, final int rounds) throws InterruptedException {
        final AtomicInteger started = new AtomicInteger();
        final AtomicInteger finished = new AtomicInteger();
        final FastHashMapPalette<Object>[] shared = new FastHashMapPalette[1];
        final int[] present = new int[1];
        final Throwable[] failure = new Throwable[1];
        final Thread other = new Thread(() -> {
            for (int round = 1; round <= rounds; round++) {
                while (started.get() < round) Thread.onSpinWait();
                try {
                    for (int i = present[0] - 1; i >= 0; i--) same(i, shared[0].idFor(VALUES[i], (bits, last) -> -2), "search by the other thread");
                } catch (final Throwable thrown) {
                    failure[0] = thrown;
                }
                finished.set(round);
            }
        });
        other.setDaemon(true);
        other.start();
        for (int round = 1; round <= rounds; round++) {
            final int bits = 3 + random.nextInt(3);
            final int first = 1 + random.nextInt((1 << bits) - 1);
            final FastHashMapPalette<Object> palette = FastHashMapPalette.create(bits, Arrays.asList(VALUES).subList(0, first));
            shared[0] = palette;
            present[0] = first;
            started.set(round);
            for (int i = first; i < 1 << bits; i++) same(i, palette.idFor(VALUES[i], (wanted, last) -> -2), "new entry of " + first);
            while (finished.get() < round) Thread.onSpinWait();
            if (failure[0] != null) throw new AssertionError(failure[0]);
            same(1 << bits, palette.getSize(), "size after both threads");
            for (int i = 0; i < 1 << bits; i++) {
                same(i, palette.idFor(VALUES[i], (wanted, last) -> -2), "entry after both threads");
                if (palette.valueFor(i) != VALUES[i]) throw new AssertionError("value " + i + " after both threads");
            }
        }
        other.join();
    }

    private static void lists(final Random random, final int rounds) {
        for (int round = 0; round < rounds; round++) {
            final ShortList list = new ShortList();
            final List<Short> model = new ArrayList<>();
            final int range = 1 + random.nextInt(random.nextBoolean() ? 10 : 4096);
            for (int step = random.nextInt(300); step > 0; step--) {
                final short value = (short) (random.nextInt(range) - (random.nextInt(8) == 0 ? 2048 : 0));
                switch (random.nextInt(20)) {
                    case 0 -> {
                        if (random.nextInt(4) == 0) {
                            list.clear();
                            model.clear();
                        }
                    }
                    case 1 -> list.setMinCapacity(random.nextInt(64) - 8);
                    case 2, 3, 4, 5, 6, 7, 8 -> {
                        final int place = model.indexOf(value);
                        same(place >= 0, list.remove(value), "remove");
                        if (place >= 0) {
                            final Short last = model.removeLast();
                            if (place < model.size()) model.set(place, last);
                        }
                    }
                    default -> {
                        final boolean isNew = !model.contains(value);
                        if (isNew) model.add(value);
                        same(isNew, list.add(value), "add");
                    }
                }
                same(model.size(), list.size(), "size of the list");
            }
            for (int i = 0; i < model.size(); i++) same(model.get(i), list.getRaw(i), "entry " + i);
        }
    }

    public static void main(final String[] args) throws InterruptedException {
        Arrays.setAll(VALUES, i -> "value " + i);
        for (final Object value : VALUES) IDS.add(value);
        final int rounds = Integer.parseInt(args[0]);
        final long seed = args.length > 1 ? Long.parseLong(args[1]) : 26_3L;
        palettes(new Random(seed), rounds);
        System.out.println("ok " + rounds + " random palettes");
        searches(new Random(seed + 2), rounds * 5);
        System.out.println("ok " + rounds * 5 + " palettes searched by another thread");
        lists(new Random(seed + 1), rounds);
        System.out.println("ok " + rounds + " random lists");
        same(1, VarInt.getByteSize(5), "size of a short number");
        System.out.println("PASS");
    }
}
