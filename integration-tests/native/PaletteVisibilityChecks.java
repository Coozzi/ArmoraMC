import ca.spottedleaf.moonrise.patches.fast_palette.FastHashMapPalette;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.core.IdMapper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.MissingPaletteEntryException;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/**
 * The server thread adds block types to a section while the light engine reads it on another thread without a lock.
 * A reader must see the old or the new block. It must never find an entry missing or empty. Before that, one thread compares the palettes with a list.
 *
 * <p>usage: PaletteVisibilityChecks SECONDS [speed]. Only a processor that may reorder memory accesses, such as ARM64, can fail.</p>
 */
public final class PaletteVisibilityChecks {
    private static final int KINDS = 5, TYPES = 1 << KINDS + 3; // up to 16 entries in a list, then hash tables with 5 to 8 bits
    private static final String[] KIND = {"list", "5 bits", "6 bits", "7 bits", "8 bits"};
    private static final Object[] VALUES = new Object[5000];
    private static final IdMapper<Object> ALL = new IdMapper<>();
    static { for (int i = 0; i < VALUES.length; i++) ALL.add(VALUES[i] = "block " + i); }
    private static final Strategy<Object> STRATEGY = Strategy.createForBlockStates(ALL);
    /** For every kind of palette: steps, missing entries, empty entries, wrong entries, empty last entries of the list. */
    private static final AtomicLongArray COUNTS = new AtomicLongArray(KINDS * 5);
    private static volatile PalettedContainer<Object> section;
    private static volatile int round;
    private static volatile boolean stop;

    /** A reader tells the writer which place it watches, so that every new entry meets a reader. */
    private static final class Reader extends Thread {
        private volatile int at, done;
        private final boolean list;

        Reader(final boolean list) { this.list = list; this.setDaemon(true); }

        @Override public void run() {
            for (int next = 1; ; next++) {
                while (round < next) { if (stop) return; Thread.onSpinWait(); }
                final PalettedContainer<Object> read = section;
                for (int i = 1; i < TYPES; i++) {
                    this.at = next * TYPES + i;
                    if (this.list) this.last(read, i); else this.block(read, i);
                }
                this.done = next;
            }
        }

        private void block(final PalettedContainer<Object> read, final int i) {
            final int kind = kind(i); COUNTS.getAndIncrement(kind * 5);
            for (;;) {
                final Object value;
                try { value = read.get(i); } catch (final MissingPaletteEntryException missing) { COUNTS.getAndIncrement(kind * 5 + 1); return; }
                if (value == VALUES[0]) continue;
                if (value != VALUES[i]) COUNTS.getAndIncrement(kind * 5 + (value == null ? 2 : 3));
                return;
            }
        }

        /** Goes through the entries as the code against x-ray does. */
        private void last(final PalettedContainer<Object> read, final int i) {
            for (;;) {
                final Palette<Object> palette = read.data.palette(); final int size = palette.getSize();
                Object value = null;
                try { value = palette.valueFor(size - 1); } catch (final MissingPaletteEntryException missing) { }
                if (value == null) COUNTS.getAndIncrement(kind(i) * 5 + 4);
                if (size > i) return;
            }
        }
    }

    private static int kind(final int id) { return id < 16 ? 0 : Math.min(KINDS - 1, 28 - Integer.numberOfLeadingZeros(id)); }

    private static void put(final PalettedContainer<Object> to, final int i) { to.getAndSet(i & 15, i >> 8, i >> 4 & 15, VALUES[i]); }

    private static void same(final Object expected, final Object found, final String what) {
        if (!expected.equals(found)) throw new AssertionError(what + ": expected " + expected + ", found " + found);
    }

    /** One thread and random operations: both kinds of palettes must behave like a plain list, also for ids that do not exist. */
    private static void model(final Random random, final int rounds) {
        for (int round = 0; round < rounds; round++) {
            final boolean hash = random.nextBoolean(); final int bits = 1 + random.nextInt(hash ? 8 : 4), most = 1 << bits, range = 1 + random.nextInt(2 * most);
            List<Object> list = new ArrayList<>(); for (int i = random.nextInt(most + 1); i > 0; i--) list.add(VALUES[random.nextInt(range)]);
            Palette<Object> palette = hash ? FastHashMapPalette.create(bits, List.copyOf(list)) : LinearPalette.create(bits, List.copyOf(list));
            for (int step = random.nextInt(60); step > 0; step--) {
                final int kind = random.nextInt(20);
                if (kind == 0) {
                    final FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer()); list = new ArrayList<>(); final int count = random.nextInt(most + 1); buffer.writeVarInt(count);
                    for (int i = 0; i < count; i++) { final int id = random.nextInt(range); list.add(VALUES[id]); buffer.writeVarInt(id); }
                    palette.read(buffer, ALL);
                } else if (kind == 1) {
                    final Palette<Object> old = palette; palette = palette.copy(); final List<Object> kept = list;
                    if (list.size() < most) old.idFor("only in the old one", (wanted, last) -> -1);
                    same(kept.size(), palette.getSize(), "size of a copy");
                } else {
                    final Object value = VALUES[random.nextInt(range)]; int expected = list.indexOf(value);
                    if (expected < 0 && list.size() < most) { expected = list.size(); list.add(value); } else if (expected < 0) expected = -100 - bits - 1;
                    same(expected, palette.idFor(value, (wanted, last) -> -100 - wanted), "idFor");
                }
                same(list.size(), palette.getSize(), "size");
                for (int id = -2; id < most + 3; id++) {
                    Object found; try { found = palette.valueFor(id); } catch (final MissingPaletteEntryException missing) { found = "missing"; }
                    same(id >= 0 && id < list.size() ? list.get(id) : "missing", found, "value " + id);
                }
                final Object wanted = VALUES[random.nextInt(range)]; same(list.contains(wanted), palette.maybeHas(value -> value == wanted), "maybeHas");
                final FriendlyByteBuf written = new FriendlyByteBuf(Unpooled.buffer()), expected = new FriendlyByteBuf(Unpooled.buffer()); palette.write(written, ALL);
                expected.writeVarInt(list.size()); for (final Object value : list) expected.writeVarInt(ALL.getId(value));
                same(expected, written, "bytes"); same(expected.readableBytes(), palette.getSerializedSize(ALL), "announced bytes");
            }
        }
    }

    private static double speed(final int types) {
        final PalettedContainer<Object> filled = new PalettedContainer<>(VALUES[0], STRATEGY);
        for (int i = 1; i < 4096; i++) filled.getAndSet(i & 15, i >> 8, i >> 4 & 15, VALUES[i * 7 % types]);
        double best = Double.MAX_VALUE; int found = 0;
        for (int run = 0; run < 60; run++) {
            final long start = System.nanoTime();
            for (int again = 0; again < 200; again++) for (int i = 0; i < 4096; i++) if (filled.get(i) == VALUES[1]) found++;
            best = Math.min(best, (System.nanoTime() - start) / (200.0 * 4096));
        }
        if (found == 0) throw new AssertionError("block 1 is missing");
        return best;
    }

    private static double growth() {
        double best = Double.MAX_VALUE;
        for (int run = 0; run < 60; run++) {
            final long start = System.nanoTime();
            for (int again = 0; again < 300; again++) {
                final PalettedContainer<Object> grown = new PalettedContainer<>(VALUES[0], STRATEGY);
                for (int i = 1; i < 64; i++) put(grown, i);
            }
            best = Math.min(best, (System.nanoTime() - start) / 300.0);
        }
        return best;
    }

    public static void main(final String[] args) throws Exception {
        model(new Random(26_3), 4000); System.out.println("PASS: 4000 palettes behave like a list");
        if (args.length > 1) {
            for (int again = 0; again < 2; again++) System.out.printf("SPEED ns per block: 12 types %.3f, 24 types %.3f, 100 types %.3f; ns for a section that gets 63 types: %.0f%n", speed(12), speed(24), speed(100), growth());
        }
        final Reader[] readers = {new Reader(false), new Reader(true)};
        for (final Reader reader : readers) reader.start();
        final long end = System.nanoTime() + (long)(Double.parseDouble(args[0]) * 1e9);
        int rounds = 0;
        while (System.nanoTime() < end) {
            final PalettedContainer<Object> write = new PalettedContainer<>(VALUES[0], STRATEGY);
            section = write; round = ++rounds;
            for (int i = 1; i < TYPES; i++) {
                for (final Reader reader : readers) while (reader.at < rounds * TYPES + i) Thread.onSpinWait();
                put(write, i);
            }
            for (final Reader reader : readers) while (reader.done < rounds) Thread.onSpinWait();
            for (int i = 0; i < TYPES; i++) if (write.get(i) != VALUES[i]) throw new AssertionError("place " + i + " holds " + write.get(i));
        }
        stop = true; long bad = 0;
        for (int kind = 0; kind < KINDS; kind++) {
            System.out.printf("%-6s steps %d, missing %d, empty %d, wrong %d, empty last entries %d%n", KIND[kind], COUNTS.get(kind * 5), COUNTS.get(kind * 5 + 1), COUNTS.get(kind * 5 + 2), COUNTS.get(kind * 5 + 3), COUNTS.get(kind * 5 + 4));
            for (int i = 1; i < 5; i++) bad += COUNTS.get(kind * 5 + i);
        }
        System.out.println(bad == 0 ? "PASS: " + rounds + " sections" : "FAIL: " + bad + " reads of " + rounds + " sections went wrong");
        System.exit(bad == 0 ? 0 : 1);
    }
}
