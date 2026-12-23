package org.mcserver.acceleration;

import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Natural mob spawning looks up the same chunk, biome and mob list several times per attempt, and most attempts
 * fail. The shortened lookups give the same answers, in the same order of random numbers and events:
 *
 * <ul>
 *   <li>the first block and the structures come from the chunk at hand,
 *   <li>the biome is only looked up on its own for the one category that needs it,
 *   <li>no event is created while no plugin listens. This is asked at every attempt. With a listener the original
 *       order of steps runs, because a listener may change the world,
 *   <li>the position is tested before the mob list, and a mob that was just drawn from a list is not searched in it,
 *   <li>the spawn cost is only looked up for mobs that have one in some biome.
 * </ul>
 *
 * <p>{@code -Darmoramc.disableSpawnLookups=true} brings the original lookups back.
 */
public final class SpawnLookups {
    public static final boolean ENABLED = !Boolean.getBoolean("armoramc.disableSpawnLookups");
    /** Test only: repeat every original lookup and count the answers that differ. The original answer is the one used. */
    public static final boolean VERIFY = ENABLED && Boolean.getBoolean("armoramc.spawnLookupsVerify");

    /** The lookups that {@link #VERIFY} compares. */
    public static final int START = 0;
    public static final int DRAWN = 1;
    public static final int COSTS = 2;
    public static final int STRUCTURES = 3;
    /** The whole check of a position: the same result, and the same random numbers used. */
    public static final int CHECKS = 4;
    /** The attempts that {@link EmptySpawns} skips: their mob list is empty. */
    public static final int SKIPPED = 5;
    private static final int DIFFERENCES = 6;
    private static final AtomicLongArray COUNTS = new AtomicLongArray(DIFFERENCES + 1);

    private SpawnLookups() {}

    /** Whether a plugin wants to see spawn attempts right now. */
    public static boolean hasListeners() {
        return PreCreatureSpawnEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    /** Test only: counts one comparison. */
    public static void compared(final int lookup, final boolean same) {
        COUNTS.getAndIncrement(lookup);
        if (!same) {
            COUNTS.getAndIncrement(DIFFERENCES);
        }
    }

    /** Test only. */
    public static String status() {
        return "start=" + COUNTS.get(START) + " drawn=" + COUNTS.get(DRAWN) + " costs=" + COUNTS.get(COSTS)
            + " structures=" + COUNTS.get(STRUCTURES) + " checks=" + COUNTS.get(CHECKS)
            + " skipped=" + COUNTS.get(SKIPPED) + " differences=" + COUNTS.get(DIFFERENCES);
    }
}
