package org.mcserver.acceleration;

import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;

/**
 * Tells whether an event has to be created at all. Without a listener, calling it only checks the thread.
 * {@code -Darmoramc.disableUnheardEventSkipping=true} creates every event again.
 */
public final class QuietEvents {
    private static final boolean ENABLED = !Boolean.getBoolean("armoramc.disableUnheardEventSkipping");

    private QuietEvents() {
    }

    /** False if nobody listens. A call from a wrong thread still needs the event, because that is an error. */
    public static boolean needed(final HandlerList listeners) {
        return !ENABLED || listeners.getRegisteredListeners().length != 0 || !Bukkit.isPrimaryThread();
    }
}
