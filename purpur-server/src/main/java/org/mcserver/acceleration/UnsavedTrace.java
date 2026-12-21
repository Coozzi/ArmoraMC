package org.mcserver.acceleration;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Diagnostic only: counts the call paths that first mark a loaded chunk unsaved. */
public final class UnsavedTrace {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.traceUnsaved");
    private static final ConcurrentHashMap<String, LongAdder> SITES = new ConcurrentHashMap<>();

    private UnsavedTrace() {}

    /** Call from the chunk's markUnsaved override when the chunk changes from saved to unsaved. */
    public static void marked() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        var key = new StringBuilder();
        // 0 is this method and 1 the markUnsaved override.
        for (int i = 2; i < Math.min(stack.length, 9); i++) {
            if (i > 2) key.append(" < ");
            String type = stack[i].getClassName();
            key.append(type, type.lastIndexOf('.') + 1, type.length()).append('.')
                .append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
        }
        SITES.computeIfAbsent(key.toString(), k -> new LongAdder()).increment();
    }

    public static void reset() {
        SITES.clear();
    }

    public static Map<String, Long> sites() {
        var copy = new TreeMap<String, Long>();
        SITES.forEach((site, count) -> copy.put(site, count.sum()));
        return copy;
    }
}
