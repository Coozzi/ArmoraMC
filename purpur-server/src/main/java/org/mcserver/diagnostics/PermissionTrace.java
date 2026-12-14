package org.mcserver.diagnostics;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

// Opt in for one player, then issue 'trace' again to inspect the bounded history.
public final class PermissionTrace {
    private static volatile String target;
    private static final ArrayDeque<String> records = new ArrayDeque<>();
    private PermissionTrace() {}

    public static boolean active() { return target != null; }

    public static void record(String player, String node, Object delegate, boolean result, long start) {
        long duration = System.nanoTime() - start;
        if (player == null || !player.equalsIgnoreCase(target)) return;
        synchronized (records) {
            if (!player.equalsIgnoreCase(target)) return;
            if (records.size() == 128) records.removeFirst();
            String clean = node != null && node.matches("[a-zA-Z0-9_.*:-]{1,128}") ? node : "<redacted>";
            records.addLast(clean + " result=" + result + " provider=" + delegate.getClass().getName()
                + " ns=" + duration);
        }
    }

    public static List<String> inspect(String name) {
        synchronized (records) {
            if ("stop".equalsIgnoreCase(name)) {
                target = null;
                records.clear();
                return List.of("Permission trace stopped");
            }
            if (!name.matches("[A-Za-z0-9_]{1,16}")) return List.of("Invalid player name");
            if (!name.equalsIgnoreCase(target)) {
                records.clear();
                target = name.toLowerCase(Locale.ROOT);
                return List.of("Tracing " + name + " (last 128 checks). Repeat to read, use trace stop to clear.");
            }
            return records.isEmpty() ? List.of("No permission checks yet") : List.copyOf(records);
        }
    }
}
