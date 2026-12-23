package org.mcserver.diagnostics;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

// Opt in for one player, then issue 'trace' again to inspect the bounded history.
public final class PermissionTrace {
    private static volatile String target;
    static final int LIMIT = 512;
    // The latest check of each node and result, oldest first. Sending a player the command tree checks
    // about 100 nodes at once, so a plain log of recent checks would lose the one being looked for.
    private static final LinkedHashMap<String, Entry> records = new LinkedHashMap<>();
    private record Entry(String detail, long checks) {}
    private PermissionTrace() {}

    public static boolean active() { return target != null; }

    public static void record(String player, String node, Object delegate, boolean result, long start) {
        long duration = System.nanoTime() - start;
        if (player == null || !player.equalsIgnoreCase(target)) return;
        synchronized (records) {
            if (!player.equalsIgnoreCase(target)) return;
            String clean = node != null && node.matches("[a-zA-Z0-9_.*:-]{1,128}") ? node : "<redacted>";
            String key = clean + " result=" + result;
            Entry previous = records.remove(key);
            if (records.size() == LIMIT) records.pollFirstEntry();
            records.put(key, new Entry(" provider=" + delegate.getClass().getName() + " ns=" + duration,
                previous == null ? 1 : previous.checks() + 1));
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
                return List.of("Tracing " + name + " (latest check per node). Repeat to read, use trace stop to clear.");
            }
            return records.isEmpty() ? List.of("No permission checks yet") : records.entrySet().stream()
                .map(e -> e.getKey() + e.getValue().detail() + " checks=" + e.getValue().checks()).toList();
        }
    }
}
