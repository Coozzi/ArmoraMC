package org.mcserver.test;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Test-only diagnostic. No raw JFR events or world paths go into reports. */
final class SaveTrace implements AutoCloseable {
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final long serverThread = Thread.currentThread().threadId();
    private final Recording recording = new Recording();
    private final List<Window> windows = new ArrayList<>(12);
    private Instant start;
    private long cpuStart;

    private static final class Window {
        final Instant from, to;
        final long wall, cpu;
        long waitNs, flushWait, monitor, gc;

        Window(Instant from, Instant to, long wall, long cpu) {
            this.from = from;
            this.to = to;
            this.wall = wall;
            this.cpu = cpu;
        }

        String json() {
            return "{\"wallNs\":" + wall + ",\"serverCpuNs\":" + cpu + ",\"waitNs\":" + waitNs
                    + ",\"flushWaitNs\":" + flushWait + ",\"monitorNs\":" + monitor + ",\"gcPauseNs\":" + gc + "}";
        }
    }

    void startRecording() {
        if (!threads.isCurrentThreadCpuTimeSupported() || !threads.isThreadCpuTimeEnabled())
            throw new IllegalStateException("Server thread CPU time unavailable");
        recording.setMaxSize(32L << 20);
        recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(2)).withStackTrace();
        recording.enable("jdk.ThreadPark").withThreshold(Duration.ofNanos(100_000)).withStackTrace();
        recording.enable("jdk.JavaMonitorWait").withThreshold(Duration.ofNanos(100_000)).withStackTrace();
        recording.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofNanos(100_000));
        recording.enable("jdk.GCPhasePause").withoutThreshold();
        recording.start();
    }

    void begin() {
        start = Instant.now();
        cpuStart = threads.getCurrentThreadCpuTime();
    }

    void end(long elapsed) {
        windows.add(new Window(start, Instant.now(), elapsed, threads.getCurrentThreadCpuTime() - cpuStart));
    }

    private static String category(RecordedEvent event) {
        if (event.getStackTrace() == null) return "unknown";
        for (var frame : event.getStackTrace().getFrames()) {
            var method = frame.getMethod();
            if (method == null) continue;
            String type = method.getType().getName();
            if (type.endsWith(".MoonriseRegionFileIO") && method.getName().equals("flush")) return "flush";
            if (type.endsWith(".PaletteReadoutCache")) return "readout";
            if (type.endsWith(".SimpleBitStorage") || type.endsWith(".NativeEngine")) return "packing";
            if (type.startsWith("java.util.zip.")) return "compression";
            if (type.startsWith("net.minecraft.nbt.")) return "nbt";
            if (type.startsWith("com.mojang.serialization.")) return "codec";
            if (type.endsWith(".RegionFile")) return "region";
            if (type.endsWith(".SerializableChunkData")) return "chunk";
            if (type.endsWith(".NewChunkHolder")) return "holder";
        }
        return "other";
    }

    String finish() throws IOException {
        recording.stop();
        var path = Files.createTempFile("mcprobe-", ".jfr");
        var samples = new TreeMap<String, Integer>();
        try {
            recording.dump(path);
            try (var file = new RecordingFile(path)) {
                while (file.hasMoreEvents()) {
                    var event = file.readEvent();
                    String name = event.getEventType().getName();
                    for (var w : windows) {
                        if (event.getEndTime().isBefore(w.from) || !event.getStartTime().isBefore(w.to)) continue;
                        if (name.equals("jdk.ExecutionSample")) {
                            samples.merge(category(event), 1, Integer::sum);
                            break;
                        }
                        Instant from = event.getStartTime().isBefore(w.from) ? w.from : event.getStartTime();
                        Instant to = event.getEndTime().isAfter(w.to) ? w.to : event.getEndTime();
                        long overlap = Duration.between(from, to).toNanos();
                        if (name.equals("jdk.GCPhasePause")) w.gc += overlap;
                        else if (event.getThread() != null && event.getThread().getJavaThreadId() == serverThread) {
                            if (name.equals("jdk.ThreadPark") || name.equals("jdk.JavaMonitorWait")) {
                                w.waitNs += overlap;
                                if (category(event).equals("flush")) w.flushWait += overlap;
                            } else if (name.equals("jdk.JavaMonitorEnter")) w.monitor += overlap;
                        }
                    }
                }
            }
        } finally {
            Files.deleteIfExists(path);
        }
        String counts = samples.entrySet().stream().map(e -> "\"" + e.getKey() + "\":" + e.getValue())
                .collect(Collectors.joining(","));
        return "{\"saves\":[" + windows.stream().map(Window::json).collect(Collectors.joining(","))
                + "],\"samples\":{" + counts + "}}";
    }

    @Override public void close() {
        recording.close();
    }
}
