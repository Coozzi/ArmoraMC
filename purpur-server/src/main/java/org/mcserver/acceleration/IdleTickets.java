package org.mcserver.acceleration;

import java.util.concurrent.atomic.LongAdder;

/**
 * Opt-in: keep a world's chunk ticket data clean while it has no persistent ticket to store.
 *
 * <p>The chunk system removes expired tickets every tick and then marks the ticket data dirty. Without
 * forced or portal tickets that data encodes to an empty list, yet each save copies every ticket of the
 * world to find that out and writes the same file again. With the switch on, the tick only marks the data
 * dirty while a persistent ticket is loaded, while saved tickets are still waiting to be activated, or
 * while the last stored list was not empty, so that a list that has just become empty is still written
 * once. Adding or removing a ticket marks the data dirty as before.
 */
public final class IdleTickets {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.idleChunkTickets");
    /** Moonrise ticket counter for registered persistent ticket types. Moonrise uses 0 to 2. */
    public static final long COUNTER_PERSIST = 16L;
    private static final LongAdder SKIPPED = new LongAdder();

    private IdleTickets() {}

    /** Whether the per-tick purge has to mark the ticket data dirty. */
    public static boolean markDirty(final boolean persistentLoaded, final boolean waiting, final boolean lastStored) {
        if (!ENABLED || persistentLoaded || waiting || lastStored) {
            return true;
        }
        SKIPPED.increment();
        return false;
    }

    /** Purges that left the ticket data clean since the server started. */
    public static long skipped() {
        return SKIPPED.sum();
    }
}
