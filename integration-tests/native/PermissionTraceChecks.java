package org.mcserver.diagnostics;

import java.util.List;

/** Standalone checks for the opt-in permission trace. */
public final class PermissionTraceChecks {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void record(String player, String node, boolean result) {
        PermissionTrace.record(player, node, "provider", result, System.nanoTime());
    }

    private static List<String> read() {
        return PermissionTrace.inspect("Tester");
    }

    private static boolean has(List<String> lines, String start, String end) {
        return lines.stream().anyMatch(line -> line.startsWith(start) && line.endsWith(end));
    }

    public static void main(String[] args) {
        record("Tester", "ignored.before", true);
        check(!PermissionTrace.active(), "inactive by default");
        check(read().getFirst().startsWith("Tracing Tester"), "first call starts the trace");
        check(PermissionTrace.active() && read().equals(List.of("No permission checks yet")), "starts empty");

        // A player's command tree is rebuilt on join and on permission changes, about 100 nodes each time.
        record("tester", "plugin.wanted", false);
        for (int round = 0; round < 50; round++)
            for (int i = 0; i < 200; i++) record("Tester", "minecraft.command.c" + i, false);
        List<String> lines = read();
        check(has(lines, "plugin.wanted result=false provider=java.lang.String ns=", " checks=1"), "kept through refreshes");
        check(has(lines, "minecraft.command.c7 result=false ", " checks=50"), "repeats are counted");
        check(lines.size() == 201, "one entry per node and result: " + lines.size());

        // Both outcomes stay visible, the latest one last.
        record("Tester", "plugin.wanted", true);
        lines = read();
        check(has(lines, "plugin.wanted result=false ", " checks=1"), "earlier outcome kept");
        check(lines.getLast().startsWith("plugin.wanted result=true "), "latest outcome last");
        record("Tester", "plugin.wanted", false);
        check(read().getLast().startsWith("plugin.wanted result=false ") && read().getLast().endsWith(" checks=2"), "moved to the end");

        record("Someone", "other.player", true);
        record(null, "no.player", true);
        check(read().stream().noneMatch(line -> line.contains("other.player") || line.contains("no.player")), "one player only");
        record("Tester", "bad node\n", true);
        record("Tester", null, true);
        check(has(read(), "<redacted> result=true ", " checks=2"), "unusual names are hidden");

        for (int i = 0; i < 5000; i++) record("Tester", "flood.n" + i, true);
        lines = read();
        check(lines.size() == PermissionTrace.LIMIT, "bounded: " + lines.size());
        check(lines.getLast().startsWith("flood.n4999 "), "oldest entries leave first");

        check(PermissionTrace.inspect("bad name!").equals(List.of("Invalid player name")), "name check");
        check(PermissionTrace.inspect("stop").equals(List.of("Permission trace stopped")), "stop");
        check(!PermissionTrace.active(), "stopped");
        check(read().getFirst().startsWith("Tracing") && read().equals(List.of("No permission checks yet")), "stop clears");
        System.out.println("PASS PermissionTraceChecks");
    }
}
