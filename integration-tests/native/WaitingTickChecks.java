import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ProtoChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

/** Gives the containers of scheduled ticks and copies of the former ones the same random calls. Every answer must be the same. */
public final class WaitingTickChecks {
    /** The former ProtoChunkTicks. */
    private static final class OldProto<T> {
        final List<SavedTick<T>> ticks = new ArrayList<>();
        final Set<SavedTick<?>> ticksPerPosition = new ObjectOpenCustomHashSet<>(SavedTick.UNIQUE_TICK_HASH);

        void schedule(final ScheduledTick<T> tick) {
            this.add(new SavedTick<>(tick.type(), tick.pos(), 0, tick.priority()));
        }

        void add(final SavedTick<T> tick) {
            if (this.ticksPerPosition.add(tick)) this.ticks.add(tick);
        }
    }

    /** The former LevelChunkTicks. */
    private static final class OldLevel<T> {
        final Queue<ScheduledTick<T>> tickQueue = new PriorityQueue<>(ScheduledTick.DRAIN_ORDER);
        List<SavedTick<T>> pendingTicks;
        final Set<ScheduledTick<?>> ticksPerPosition = new ObjectOpenCustomHashSet<>(ScheduledTick.UNIQUE_TICK_HASH);
        BiConsumer<OldLevel<T>, ScheduledTick<T>> onTickAdded;
        boolean dirty;
        long lastSaved = Long.MIN_VALUE;

        OldLevel(final List<SavedTick<T>> pendingTicks) {
            this.pendingTicks = pendingTicks;
            for (final SavedTick<T> tick : pendingTicks) this.ticksPerPosition.add(ScheduledTick.probe(tick.type(), tick.pos()));
        }

        boolean isDirty(final long tick) {
            return this.dirty || (!this.tickQueue.isEmpty() && tick != this.lastSaved);
        }

        ScheduledTick<T> poll() {
            final ScheduledTick<T> result = this.tickQueue.poll();
            if (result != null) {
                this.ticksPerPosition.remove(result);
                this.dirty = true;
            }
            return result;
        }

        void schedule(final ScheduledTick<T> tick) {
            if (this.ticksPerPosition.add(tick)) {
                this.scheduleUnchecked(tick);
                this.dirty = true;
            }
        }

        void scheduleUnchecked(final ScheduledTick<T> tick) {
            this.tickQueue.add(tick);
            if (this.onTickAdded != null) this.onTickAdded.accept(this, tick);
        }

        boolean hasScheduledTick(final BlockPos pos, final T type) {
            return this.ticksPerPosition.contains(ScheduledTick.probe(type, pos));
        }

        void removeIf(final Predicate<ScheduledTick<T>> test) {
            for (final var iterator = this.tickQueue.iterator(); iterator.hasNext(); ) {
                final ScheduledTick<T> tick = iterator.next();
                if (test.test(tick)) {
                    iterator.remove();
                    this.dirty = true;
                    this.ticksPerPosition.remove(tick);
                }
            }
        }

        int count() {
            return this.tickQueue.size() + (this.pendingTicks != null ? this.pendingTicks.size() : 0);
        }

        List<SavedTick<T>> pack(final long currentTick) {
            this.lastSaved = currentTick;
            final List<SavedTick<T>> ticks = new ArrayList<>(this.tickQueue.size());
            if (this.pendingTicks != null) ticks.addAll(this.pendingTicks);
            final List<ScheduledTick<T>> sorted = new ArrayList<>(this.tickQueue);
            sorted.sort(Comparator.comparingLong(ScheduledTick::subTickOrder));
            for (final ScheduledTick<T> tick : sorted) ticks.add(tick.toSavedTick(currentTick));
            return ticks;
        }

        void unpack(final long currentTick) {
            if (this.pendingTicks != null) {
                this.lastSaved = currentTick;
                int subTickBase = -this.pendingTicks.size();
                for (final SavedTick<T> tick : this.pendingTicks) this.scheduleUnchecked(tick.unpack(currentTick, subTickBase++));
            }
            this.pendingTicks = null;
        }
    }

    /** Equal, but never the same: the containers must tell them apart. */
    private static final List<String> TYPES = List.of(new String("water"), new String("water"), new String("lava"), new String("sand"), new String("water"));

    private final Random random;
    private final int range;
    private final boolean extreme;
    private long subTick;
    private static long same, duplicates, big;

    private WaitingTickChecks(final long seed) {
        this.random = new Random(seed);
        this.range = new int[] {2, 4, 16, 16}[this.random.nextInt(4)];
        this.extreme = this.random.nextInt(8) == 0;
    }

    private static void check(final Object expected, final Object actual, final String what) {
        if (!Objects.equals(expected, actual)) throw new AssertionError(what + ": expected " + shorten(expected) + ", got " + shorten(actual));
        same++;
    }

    private static String shorten(final Object value) {
        final String text = String.valueOf(value);
        return text.length() > 300 ? text.substring(0, 300) + "..." : text;
    }

    private static void sameSaved(final List<SavedTick<String>> expected, final List<SavedTick<String>> actual, final String what) {
        check(expected, actual, what);
        for (int i = 0; i < expected.size(); i++) {
            if (expected.get(i).type() != actual.get(i).type()) throw new AssertionError(what + ": another type at " + i);
        }
    }

    private static void sameTick(final ScheduledTick<String> expected, final ScheduledTick<String> actual, final String what) {
        check(expected, actual, what);
        if (expected != null && expected.type() != actual.type()) throw new AssertionError(what + ": another type");
    }

    private int coordinate(final int size) {
        if (this.extreme && this.random.nextInt(4) == 0) {
            return new int[] {Integer.MIN_VALUE, Integer.MAX_VALUE, -1, 1 << 25, -(1 << 25), 4096, this.random.nextInt()}[this.random.nextInt(7)];
        }
        return this.random.nextInt(size) - 5;
    }

    private BlockPos pos() {
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(this.coordinate(this.range), this.coordinate(this.range * 4), this.coordinate(this.range));
        return this.random.nextBoolean() ? pos : pos.immutable();
    }

    private String type() {
        return TYPES.get(this.random.nextInt(TYPES.size()));
    }

    private TickPriority priority() {
        return TickPriority.values()[this.random.nextInt(TickPriority.values().length)];
    }

    private int delay() {
        return switch (this.random.nextInt(8)) {
            case 0 -> this.random.nextInt();
            case 1 -> -this.random.nextInt(20);
            default -> this.random.nextInt(30);
        };
    }

    private ScheduledTick<String> tick(final long now) {
        return new ScheduledTick<>(this.type(), this.pos(), now + this.random.nextInt(20) - 3, this.priority(), this.subTick++);
    }

    private int many() {
        return switch (this.random.nextInt(10)) {
            case 0 -> 0;
            case 1 -> 300 + this.random.nextInt(1500);
            case 2, 3 -> 5 + this.random.nextInt(8);
            default -> this.random.nextInt(90);
        };
    }

    /** What is saved for a chunk. The file can contain a tick more than once. */
    private List<SavedTick<String>> saved() {
        final List<SavedTick<String>> ticks = new ArrayList<>();
        for (int i = this.many(); i > 0; i--) {
            if (!ticks.isEmpty() && this.random.nextInt(12) == 0) {
                final SavedTick<String> other = ticks.get(this.random.nextInt(ticks.size()));
                ticks.add(new SavedTick<>(other.type(), other.pos(), this.delay(), this.priority()));
                duplicates++;
            } else {
                ticks.add(new SavedTick<>(this.type(), this.pos().immutable(), this.delay(), this.priority()));
            }
        }
        return ticks;
    }

    private void round() {
        final OldProto<String> oldProto = new OldProto<>();
        final ProtoChunkTicks<String> proto;
        if (this.random.nextInt(4) == 0) {
            final List<SavedTick<String>> saved = this.saved();
            saved.forEach(oldProto::add);
            proto = ProtoChunkTicks.load(saved);
        } else {
            proto = new ProtoChunkTicks<>();
        }
        this.proto(oldProto, proto, this.many());
        final OldLevel<String> oldLevel;
        final LevelChunkTicks<String> level;
        switch (this.random.nextInt(6)) {
            case 0 -> {
                final List<SavedTick<String>> saved = this.saved();
                oldLevel = new OldLevel<>(saved);
                level = new LevelChunkTicks<>(saved);
            }
            case 1 -> {
                oldLevel = new OldLevel<>(List.of());
                oldLevel.pendingTicks = null;
                level = new LevelChunkTicks<>();
            }
            default -> {
                oldLevel = new OldLevel<>(List.copyOf(oldProto.ticks));
                level = this.convert(proto);
                // The finished chunk has its own ticks. What happens to the unfinished one later must not reach it.
                this.proto(oldProto, proto, this.random.nextInt(30));
            }
        }
        if (oldLevel.count() > 256) big++;
        this.level(oldLevel, level);
    }

    /** The method that the server uses if this version has it. */
    private static java.lang.reflect.Method unpack;
    static {
        try {
            unpack = ProtoChunkTicks.class.getMethod("armora$unpack");
        } catch (final NoSuchMethodException former) {
            unpack = null;
        }
    }

    @SuppressWarnings("unchecked")
    private LevelChunkTicks<String> convert(final ProtoChunkTicks<String> proto) {
        try {
            return unpack == null || this.random.nextInt(4) == 0 ? new LevelChunkTicks<>(proto.scheduledTicks()) : (LevelChunkTicks<String>)unpack.invoke(proto);
        } catch (final ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private void proto(final OldProto<String> old, final ProtoChunkTicks<String> ticks, final int calls) {
        for (int i = 0; i < calls; i++) {
            if (this.random.nextInt(4) != 0) {
                final ScheduledTick<String> tick = this.tick(100);
                old.schedule(tick);
                ticks.schedule(tick);
            }
            final BlockPos pos = this.pos();
            final String type = this.type();
            check(old.ticksPerPosition.contains(SavedTick.probe(type, pos)), ticks.hasScheduledTick(pos, type), "proto has");
            check(old.ticks.size(), ticks.count(), "proto count");
        }
        sameSaved(old.ticks, ticks.pack(this.random.nextLong()), "proto pack");
        sameSaved(old.ticks, ticks.scheduledTicks(), "proto scheduledTicks");
    }

    private record Added(ScheduledTick<String> tick, ScheduledTick<String> first, int count, boolean known) {}

    private void level(final OldLevel<String> old, final LevelChunkTicks<String> ticks) {
        final List<Added> oldAdded = new ArrayList<>(), added = new ArrayList<>();
        long now = this.random.nextInt(5) == 0 ? this.random.nextLong() : this.random.nextInt(1000);
        final int unpackAt = this.random.nextInt(60);
        for (int i = 0; i < 120; i++) {
            if (i == unpackAt) {
                old.unpack(now);
                ticks.unpack(now);
            }
            switch (this.random.nextInt(14)) {
                case 0, 1, 2, 3 -> {
                    final ScheduledTick<String> tick = this.tick(now);
                    old.schedule(tick);
                    ticks.schedule(tick);
                }
                case 4, 5 -> {
                    sameTick(old.tickQueue.peek(), ticks.peek(), "peek");
                    sameTick(old.poll(), ticks.poll(), "poll");
                }
                case 6 -> {
                    final int part = this.random.nextInt(4);
                    old.removeIf(tick -> (tick.pos().getX() & 3) == part);
                    ticks.removeIf(tick -> (tick.pos().getX() & 3) == part);
                }
                case 7 -> check(new ArrayList<>(old.tickQueue), ticks.getAll().toList(), "getAll");
                case 8 -> sameSaved(old.pack(now), ticks.pack(now), "pack");
                case 9 -> now++;
                case 10 -> {
                    old.dirty = false;
                    ticks.moonrise$clearDirty();
                }
                case 11 -> {
                    if (this.random.nextInt(3) == 0) {
                        old.onTickAdded = null;
                        ticks.setOnTickAdded(null);
                    } else {
                        old.onTickAdded = (container, tick) -> oldAdded.add(new Added(tick, container.tickQueue.peek(), container.count(), container.hasScheduledTick(tick.pos(), tick.type())));
                        ticks.setOnTickAdded((container, tick) -> added.add(new Added(tick, container.peek(), container.count(), container.hasScheduledTick(tick.pos(), tick.type()))));
                    }
                }
                case 12 -> {
                    // Unpacking a second time does nothing.
                    if (i > unpackAt) {
                        old.unpack(now);
                        ticks.unpack(now);
                    }
                }
                default -> { }
            }
            final BlockPos pos = this.pos();
            final String type = this.type();
            check(old.hasScheduledTick(pos, type), ticks.hasScheduledTick(pos, type), "has");
            check(old.count(), ticks.count(), "count");
            check(old.isDirty(now), ticks.moonrise$isDirty(now), "dirty");
        }
        check(oldAdded, added, "listener");
        sameSaved(old.pack(now), ticks.pack(now), "last pack");
        while (!old.tickQueue.isEmpty()) sameTick(old.poll(), ticks.poll(), "last poll");
        sameTick(null, ticks.poll(), "empty");
        check(old.count(), ticks.count(), "last count");
    }

    /** Several threads may ask at the same time as long as nobody changes the ticks. */
    private static void readers() throws InterruptedException {
        for (int round = 0; round < 60; round++) {
            final List<SavedTick<String>> saved = new ArrayList<>();
            for (int i = 0; i < 3000; i++) saved.add(new SavedTick<>(TYPES.get(i % 5), new BlockPos(i & 15, i >> 8, i >> 4 & 15), 0, TickPriority.NORMAL));
            final LevelChunkTicks<String> ticks = new LevelChunkTicks<>(saved);
            final AtomicInteger wrong = new AtomicInteger();
            final CountDownLatch start = new CountDownLatch(1);
            final Thread[] threads = new Thread[4];
            for (int t = 0; t < threads.length; t++) {
                final int offset = t * 700;
                threads[t] = new Thread(() -> {
                    try {
                        start.await();
                    } catch (final InterruptedException ex) {
                        return;
                    }
                    for (int i = 0; i < 3000; i++) {
                        final SavedTick<String> tick = saved.get((i + offset) % 3000);
                        if (!ticks.hasScheduledTick(tick.pos(), tick.type())) wrong.incrementAndGet();
                    }
                });
                threads[t].start();
            }
            start.countDown();
            for (final Thread thread : threads) thread.join();
            check(0, wrong.get(), "readers in several threads");
        }
    }

    /** One thread adds ticks to an unfinished chunk while two others ask. Nobody may lose a tick that was there before the question. */
    private static void writer() throws InterruptedException {
        final int chunks = 60_000;
        final AtomicInteger lost = new AtomicInteger(), early = new AtomicInteger();
        final AtomicReference<Growing> now = new AtomicReference<>(new Growing());
        final Thread[] readers = new Thread[2];
        for (int t = 0; t < readers.length; t++) {
            final int step = t * 2 + 1;
            readers[t] = new Thread(() -> {
                int i = 0;
                for (Growing growing; (growing = now.get()) != null; ) {
                    final int there = growing.added;
                    if (there > 0) {
                        i = (i + step) % there;
                        if (!growing.ticks.hasScheduledTick(Growing.pos(i), "a")) lost.incrementAndGet();
                    }
                    if (growing.ticks.hasScheduledTick(Growing.pos(Growing.MOST), "a")) early.incrementAndGet();
                }
            });
            readers[t].setUncaughtExceptionHandler((thread, ex) -> {
                ex.printStackTrace();
                lost.addAndGet(1_000_000);
            });
            readers[t].start();
        }
        int again = 0;
        for (int chunk = 0; chunk < chunks; chunk++) {
            final Growing growing = new Growing();
            now.set(growing);
            final int size = 9 + chunk % Math.min(Growing.MOST - 9, chunk % 50 == 0 ? Growing.MOST : 40);
            for (int i = 0; i < size; i++) {
                growing.ticks.schedule(new ScheduledTick<>("a", Growing.pos(i), 0, i));
                growing.added = i + 1;
            }
            for (int i = 0; i < size; i++) growing.ticks.schedule(new ScheduledTick<>("a", Growing.pos(i), 0, i));
            again += growing.ticks.count() - size;
        }
        now.set(null);
        for (final Thread reader : readers) reader.join();
        check(0, again, "ticks that were scheduled twice, because another thread asked meanwhile");
        check(0, lost.get(), "ticks that another thread did not find");
        check(0, early.get(), "ticks that nobody scheduled");
    }

    private static final class Growing {
        static final int MOST = 700;
        final ProtoChunkTicks<String> ticks = new ProtoChunkTicks<>();
        volatile int added;

        static BlockPos pos(final int i) {
            return new BlockPos(i & 15, 60 + (i >> 8), i >> 4 & 15);
        }
    }

    public static void main(final String[] args) throws InterruptedException {
        final int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 20_000;
        for (int seed = 0; seed < rounds; seed++) {
            try {
                new WaitingTickChecks(seed).round();
            } catch (final AssertionError | RuntimeException ex) {
                throw new AssertionError("round " + seed + ": " + ex, ex);
            }
        }
        readers();
        // The former version is no safer than a hash set of fastutil, so it need not pass.
        if (unpack != null) writer();
        if (big < rounds / 40 || duplicates < rounds) throw new AssertionError("the rounds do not cover enough: " + big + " large, " + duplicates + " duplicates");
        System.out.println("PASS " + rounds + " rounds, " + same + " equal answers, " + big + " chunks with more than 256 waiting ticks, " + duplicates + " duplicates in saved chunks" + (unpack == null ? ", former version" : ""));
    }
}
