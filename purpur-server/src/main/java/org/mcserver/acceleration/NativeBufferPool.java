package org.mcserver.acceleration;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.concurrent.atomic.AtomicBoolean;

// Borrow exclusively for the duration of one synchronous call. Never wait on a save thread.
final class NativeBufferPool {
    static final int LIMIT = Math.min(32, Runtime.getRuntime().availableProcessors());
    static final int BYTES = 4096 * Integer.BYTES + 256 * Long.BYTES;
    private static final long INPUT_BYTES = 4096L * Integer.BYTES;
    private static final long OUTPUT_BYTES = 256L * Long.BYTES;
    private final Buffers[] slots = new Buffers[LIMIT];

    static final class Buffers {
        private final MemorySegment input;
        private final MemorySegment output;
        private final MemorySegment countOut;
        private final MemorySegment coordsOut;
        private final AtomicBoolean borrowed = new AtomicBoolean();

        private Buffers(MemorySegment slab, int index) {
            MemorySegment allocation = slab.asSlice((long) index * BYTES, BYTES);
            input = allocation.asSlice(0, INPUT_BYTES);
            output = allocation.asSlice(INPUT_BYTES, OUTPUT_BYTES);
            countOut = input.asSlice(0, 64);
            coordsOut = input.asSlice(64, 8192);
        }

        MemorySegment input() { return input; }
        MemorySegment output() { return output; }
        MemorySegment countOut() { return countOut; }
        MemorySegment coordsOut() { return coordsOut; }
    }

    NativeBufferPool() {
        MemorySegment slab = Arena.ofAuto().allocate((long) LIMIT * BYTES, 64);
        for (int i = 0; i < LIMIT; i++) slots[i] = new Buffers(slab, i);
    }

    Buffers borrow() {
        int start = Math.floorMod(Long.hashCode(Thread.currentThread().threadId()), LIMIT);
        for (int offset = 0; offset < LIMIT; offset++) {
            int index = (start + offset) % LIMIT;
            Buffers found = slots[index];
            if (found.borrowed.compareAndSet(false, true)) return found;
        }
        return null;
    }

    void release(Buffers buffers) {
        buffers.borrowed.set(false);
    }

    int allocatedBytes() {
        return LIMIT * BYTES;
    }
}
