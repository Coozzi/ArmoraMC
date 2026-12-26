package org.mcserver.acceleration;

import com.mojang.logging.LogUtils;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import org.slf4j.Logger;

/**
 * Starts a memory cleanup that is due soon right after a tick, where the server would only wait for the next one. The G1
 * collector stops the server when its area for new objects is full, at any moment of a tick. When that point is only a few
 * ticks away, the server thread fills the rest of the area with arrays that nobody keeps, and the cleanup starts at once.
 * Dead objects are never copied, so the arrays do not make the stop longer. It only comes a few ticks earlier, and there are
 * at most a quarter more of them.
 *
 * <p>Only the server thread may call this. With other collectors it does nothing.
 */
public final class GapCollections {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final MemoryPoolMXBean EDEN = ManagementFactory.getMemoryPoolMXBeans().stream()
        .filter(pool -> pool.getName().equals("G1 Eden Space")).findFirst().orElse(null);
    private static final GarbageCollectorMXBean YOUNG = ManagementFactory.getGarbageCollectorMXBeans().stream()
        .filter(collector -> collector.getName().equals("G1 Young Generation")).findFirst().orElse(null);
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.collectBetweenTicks") && EDEN != null && YOUNG != null;
    private static final boolean TRACK = Boolean.getBoolean("armoramc.trackGapCollections");

    private static final int ARRAY = 100_000; // below the size that G1 gives its own regions, even for a small heap
    private static final long SPARE = 16L << 20; // the collector may enlarge the area a little meanwhile
    private static final long MOST_FILLED = 128L << 20; // takes about 20 ms on a slow machine
    private static final long GOOD_GAP = 20_000_000L;

    private static long lastCount = -1;
    private static long gaveUpAt = -1;
    private static long lastUsed;
    private static long fastest; // bytes that all threads allocated during one tick, the recent maximum
    private static volatile byte[] filler; // volatile, so that the compiler has to create the arrays

    private GapCollections() {
    }

    /** Runs after a tick. {@code nextTick} is the {@link System#nanoTime} at which the next one is due. */
    public static void afterTick(final long nextTick) {
        final long count = YOUNG.getCollectionCount();
        final var eden = EDEN.getUsage();
        final long used = eden.getUsed(), left = eden.getCommitted() - used;
        final long grown = lastCount < 0 ? 0 : count == lastCount ? used - lastUsed : used; // the first tick follows the whole startup
        lastCount = count;
        lastUsed = used;
        fastest = Math.max(grown, fastest - fastest / 64);
        // At least four fifths of the area must be used. In a full heap it only lasts for a few ticks, and a cleanup would follow each of them.
        if (left > Math.min(Math.min(2 * fastest, MOST_FILLED), used / 4) || count == gaveUpAt) return;
        final long start = System.nanoTime(), gap = nextTick - start;
        // Filling takes about 1 ms for 8 MB. Without twice that time before the next tick, it would only add to the delay.
        if (gap < left / 4) return;
        // A short gap would hide less of the stop. Wait for a better one as long as the area lasts for another tick.
        if (gap < GOOD_GAP && left > fastest + fastest / 2) return;
        long filled = 0;
        while (filled < left + SPARE && YOUNG.getCollectionCount() == count) {
            filler = new byte[ARRAY];
            filled += ARRAY;
        }
        filler = null;
        // The collector may enlarge the area instead. Then leave it alone until its next cleanup, and do not count the arrays as a tick's work.
        if (YOUNG.getCollectionCount() == count) {
            gaveUpAt = count;
            lastUsed = EDEN.getUsage().getUsed();
        }
        if (TRACK) {
            LOGGER.info("GAP_COLLECTION started={} gapMs={} leftMiB={} filledMiB={} tookMs={} fastestMiB={}", YOUNG.getCollectionCount() != count,
                gap / 1_000_000L, left >> 20, filled >> 20, (System.nanoTime() - start) / 1_000_000L, fastest >> 20);
        }
    }
}
