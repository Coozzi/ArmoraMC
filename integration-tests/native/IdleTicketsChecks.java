package org.mcserver.acceleration;

public final class IdleTicketsChecks {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        // Persistent tickets, tickets waiting for activation and a non-empty last list always mark the data dirty.
        for (int mask = 1; mask < 8; mask++) {
            check(IdleTickets.markDirty((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0));
        }
        check(IdleTickets.skipped() == 0);
        // Only an idle world with an empty stored list stays clean, and only with the switch on.
        check(IdleTickets.markDirty(false, false, false) == !IdleTickets.ENABLED);
        check(IdleTickets.skipped() == (IdleTickets.ENABLED ? 1 : 0));
        check(IdleTickets.COUNTER_PERSIST > 2L);
    }
}
