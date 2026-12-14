package org.mcserver.acceleration;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

// Borrow exclusively for the duration of one synchronous call. Never wait on a save thread.
final class NativeBufferPool {
    static final int LIMIT = Math.min(32, Runtime.getRuntime().availableProcessors());
    static final int BYTES = 4096 * Integer.BYTES + 256 * Long.BYTES;
    private final ArrayBlockingQueue<Buffers> available = new ArrayBlockingQueue<>(LIMIT);
    private final AtomicInteger count = new AtomicInteger();

    record Buffers(MemorySegment input, MemorySegment output) {}

    Buffers borrow() {
        Buffers found = available.poll();
        if (found != null) return found;
        int n;
        do {
            n = count.get();
            if (n >= LIMIT) return null;
        } while (!count.compareAndSet(n, n + 1));
        Arena arena = Arena.ofAuto();
        return new Buffers(arena.allocate(16384, 64), arena.allocate(2048, 64));
    }

    void release(Buffers buffers) {
        available.add(buffers);
    }

    int allocatedBytes() {
        return count.get() * BYTES;
    }
}
