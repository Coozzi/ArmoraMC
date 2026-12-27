package org.mcserver.acceleration;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.jspecify.annotations.Nullable;

/**
 * Scheduled ticks that wait until their chunk starts to tick, in the order in which they came.
 * A list and a set would keep up to four objects for every tick, and a chunk with much water has hundreds of ticks. A memory cleanup has to copy each of
 * these objects. Here a tick is one reference and five numbers in two arrays.
 *
 * <p>One thread can add ticks while any number of others ask. A tick that is just being added may be missing in their answers, but never later.
 */
public final class PendingTicks<T> {
    private static final TickPriority[] PRIORITIES = TickPriority.values();
    private static final Object[] NO_TYPES = {};
    private static final int[] NO_NUMBERS = {};
    /** x, y, z, delay and priority. */
    private static final int NUMBERS = 5;
    /** Up to this number of ticks a search looks at all of them. */
    private static final int FEW = 8;
    private static final PendingTicks<?> NONE = new PendingTicks<>(true);

    private final boolean complete;
    private Object[] types = NO_TYPES;
    private int[] numbers = NO_NUMBERS;
    /** Written after the arrays and read before them, so a reader finds everything up to this index in the arrays. */
    private volatile int size;
    /** A hash table with the index of a tick plus one, zero is free. Null for few ticks, or if nobody has asked complete ones yet. */
    private volatile int @Nullable [] slots;

    public PendingTicks() {
        this(false);
    }

    private PendingTicks(final boolean complete) {
        this.complete = complete;
    }

    /** Keeps ticks that are in the list more than once. Nothing can be added to the result. */
    @SuppressWarnings("unchecked")
    public static <T> PendingTicks<T> of(final List<SavedTick<T>> ticks) {
        if (ticks.isEmpty()) {
            return (PendingTicks<T>)NONE;
        }
        final PendingTicks<T> result = new PendingTicks<>(true);
        result.resize(ticks.size());
        for (final SavedTick<T> tick : ticks) {
            result.append(tick.type(), tick.pos(), tick.delay(), tick.priority());
        }
        return result;
    }

    /** A copy without spare room. Nothing can be added to the result. */
    @SuppressWarnings("unchecked")
    public PendingTicks<T> copy() {
        final int size = this.size;
        if (size == 0) {
            return (PendingTicks<T>)NONE;
        }
        final PendingTicks<T> result = new PendingTicks<>(true);
        result.types = Arrays.copyOf(this.types, size);
        result.numbers = Arrays.copyOf(this.numbers, size * NUMBERS);
        result.size = size;
        return result;
    }

    public int size() {
        return this.size;
    }

    public SavedTick<T> get(final int index) {
        final int at = index * NUMBERS;
        return new SavedTick<>(this.type(index), this.position(at), this.numbers[at + 3], PRIORITIES[this.numbers[at + 4]]);
    }

    /** The same as {@link SavedTick#unpack} for the tick at this index. */
    public ScheduledTick<T> unpack(final int index, final long currentTick, final long currentSubTick) {
        final int at = index * NUMBERS;
        return new ScheduledTick<>(this.type(index), this.position(at), currentTick + this.numbers[at + 3], PRIORITIES[this.numbers[at + 4]], currentSubTick);
    }

    public List<SavedTick<T>> toList() {
        final int size = this.size;
        final List<SavedTick<T>> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            result.add(this.get(i));
        }
        return result;
    }

    public boolean contains(final T type, final BlockPos pos) {
        return this.find(type, pos.getX(), pos.getY(), pos.getZ()) >= 0;
    }

    /** Adds a tick unless there is one of this type at this position already. */
    public boolean add(final T type, final BlockPos pos, final int delay, final TickPriority priority) {
        if (this.complete) {
            throw new UnsupportedOperationException();
        }
        if (this.find(type, pos.getX(), pos.getY(), pos.getZ()) >= 0) {
            return false;
        }
        final int index = this.size;
        if (index == this.types.length) {
            this.resize(Math.max(4, index + (index >> 1)));
        }
        this.append(type, pos, delay, priority);
        final int[] slots = this.slots;
        if (slots != null && index < slots.length - (slots.length >> 2)) {
            this.insert(slots, index);
        } else if (index >= FEW) {
            this.slots = this.createSlots(index + 1);
        }
        return true;
    }

    private void resize(final int capacity) {
        final Object[] types = Arrays.copyOf(this.types, capacity);
        final int[] numbers = Arrays.copyOf(this.numbers, capacity * NUMBERS);
        // Another thread must not see the new arrays before their content.
        VarHandle.storeStoreFence();
        this.types = types;
        this.numbers = numbers;
    }

    private void append(final T type, final BlockPos pos, final int delay, final TickPriority priority) {
        final int index = this.size;
        final int at = index * NUMBERS;
        this.types[index] = Objects.requireNonNull(type);
        this.numbers[at] = pos.getX();
        this.numbers[at + 1] = pos.getY();
        this.numbers[at + 2] = pos.getZ();
        this.numbers[at + 3] = delay;
        this.numbers[at + 4] = priority.ordinal();
        this.size = index + 1;
    }

    @SuppressWarnings("unchecked")
    private T type(final int index) {
        return (T)this.types[index];
    }

    private BlockPos position(final int at) {
        return new BlockPos(this.numbers[at], this.numbers[at + 1], this.numbers[at + 2]);
    }

    private boolean matches(final int index, final Object type, final int x, final int y, final int z) {
        final int at = index * NUMBERS;
        return this.types[index] == type && this.numbers[at] == x && this.numbers[at + 1] == y && this.numbers[at + 2] == z;
    }

    private int find(final Object type, final int x, final int y, final int z) {
        final int size = this.size;
        if (size <= FEW) {
            for (int i = 0; i < size; i++) {
                if (this.matches(i, type, x, y, z)) {
                    return i;
                }
            }
            return -1;
        }
        int[] slots = this.slots;
        if (slots == null) {
            slots = this.createSlots(size);
            // While ticks can still come, only the thread that adds them keeps a table. This one could miss a tick that came meanwhile.
            if (this.complete) {
                this.slots = slots;
            }
        }
        final int mask = slots.length - 1;
        for (int slot = hash(x, y, z) & mask; ; slot = slot + 1 & mask) {
            final int index = slots[slot] - 1;
            if (index < 0) {
                return -1;
            }
            // One that is not yet in the size came after this question.
            if (index < size && this.matches(index, type, x, y, z)) {
                return index;
            }
        }
    }

    private int[] createSlots(final int size) {
        final int[] slots = new int[Integer.highestOneBit(size) << 2];
        for (int i = 0; i < size; i++) {
            this.insert(slots, i);
        }
        return slots;
    }

    private void insert(final int[] slots, final int index) {
        final int at = index * NUMBERS;
        final int mask = slots.length - 1;
        int slot = hash(this.numbers[at], this.numbers[at + 1], this.numbers[at + 2]) & mask;
        while (slots[slot] != 0) {
            slot = slot + 1 & mask;
        }
        slots[slot] = index + 1;
    }

    private static int hash(final int x, final int y, final int z) {
        final int mixed = ((y * 31 + z) * 31 + x) * 0x9E3779B9;
        return mixed ^ mixed >>> 16;
    }
}
