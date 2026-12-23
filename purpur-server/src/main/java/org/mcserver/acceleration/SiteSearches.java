package org.mcserver.acceleration;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import ca.spottedleaf.moonrise.patches.chunk_system.level.poi.PoiChunk;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;

/**
 * Villagers without a job, bed or bell search for one again and again, and visit several hundred chunk sections each time.
 * This reads the lists of sites in the loaded chunks first. When none of them has the wanted type and occupancy, the
 * search would find nothing, so it does not start. When one matches, or when the search may load a chunk, the original
 * search runs as before.
 *
 * <p>Off by default. {@code -Darmoramc.siteSearches=true} turns this on.
 */
public final class SiteSearches {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.siteSearches");
    /** Test only: run every search, and count the ones that found a site although none was expected. */
    public static final boolean VERIFY = ENABLED && Boolean.getBoolean("armoramc.siteSearchesVerify");

    private static final int EMPTY = 0;
    private static final int SEARCHED = 1;
    private static final int DIFFERENCES = 2;
    private static final AtomicLongArray COUNTS = new AtomicLongArray(DIFFERENCES + 1);

    private SiteSearches() {}

    /** Whether no loaded chunk of the square has a matching site and the search would not load another chunk. */
    public static boolean nothingMatches(final ServerLevel world, final int lowerX, final int lowerZ, final int upperX, final int upperZ,
                                         final Predicate<Holder<PoiType>> type, final Predicate<? super PoiRecord> occupancy, final boolean load) {
        if (!TickThread.isTickThreadFor(world, lowerX, lowerZ, upperX, upperZ)) {
            return false; // The original search reports this.
        }
        final ChunkHolderManager chunks = ((ChunkSystemServerLevel) world).moonrise$getChunkTaskScheduler().chunkHolderManager;
        for (int z = lowerZ; z <= upperZ; z++) {
            for (int x = lowerX; x <= upperX; x++) {
                final PoiChunk chunk = chunks.getPoiChunkIfLoaded(x, z, true);
                if (chunk == null) {
                    if (load) {
                        return false;
                    }
                    continue;
                }
                for (int y = chunk.minSection; y <= chunk.maxSection; y++) {
                    final PoiSection section = chunk.getSection(y);
                    if (section != null && !section.byType.isEmpty() && matches(section, type, occupancy)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean matches(final PoiSection section, final Predicate<Holder<PoiType>> type, final Predicate<? super PoiRecord> occupancy) {
        for (final Map.Entry<Holder<PoiType>, Set<PoiRecord>> entry : section.byType.entrySet()) {
            if (type.test(entry.getKey())) {
                for (final PoiRecord site : entry.getValue()) {
                    if (occupancy.test(site)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Test only: counts one search. */
    public static void compared(final boolean nothing, final boolean found) {
        COUNTS.getAndIncrement(nothing ? EMPTY : SEARCHED);
        if (nothing && found) {
            COUNTS.getAndIncrement(DIFFERENCES);
        }
    }

    /** Test only. */
    public static String status() {
        return "empty=" + COUNTS.get(EMPTY) + " searched=" + COUNTS.get(SEARCHED) + " siteDifferences=" + COUNTS.get(DIFFERENCES);
    }
}
