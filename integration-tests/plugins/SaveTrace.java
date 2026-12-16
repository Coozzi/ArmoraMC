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
    private final List<Tick> ticks = new ArrayList<>(120);
    private Instant start;
    private long cpuStart;
    private static final String STAGE_EVENT = "org.armoramc.SaveStage";
    private final boolean profileStages = Boolean.getBoolean("armoramc.profileSaveStages");

    // The event supplies a monotonic duration. Anchor it at callback entry to
    // approximate wall-clock bounds for comparison with JFR pause timestamps.
    private record Tick(Instant end, long durationNs) {}

    void tickEnd(long durationNs) {
        ticks.add(new Tick(Instant.now(), durationNs));
    }

    static long overlap(Instant from, Instant to, Instant start, Instant end) {
        Instant left = start.isBefore(from) ? from : start;
        Instant right = end.isAfter(to) ? to : end;
        return left.isBefore(right) ? Duration.between(left, right).toNanos() : 0L;
    }

    private static final class StageStats {
        private final List<Long> queue = new ArrayList<>();
        private final List<Long> work = new ArrayList<>();
        private final int[] perSave = new int[12];
        private long deflate, bytes;
        private int onServer, offServer, unknown;

        void add(RecordedEvent event, int index, long serverThread) {
            var thread = event.getThread();
            if (thread == null || thread.getJavaThreadId() <= 0) unknown++;
            else if (thread.getJavaThreadId() == serverThread) onServer++;
            else offServer++;
            queue.add(event.getLong("queueNs"));
            work.add(event.getDuration().toNanos());
            deflate += event.getLong("deflateNs");
            bytes += event.getLong("inputBytes");
            ++perSave[index];
        }

        private static String times(List<Long> values) {
            values.sort(Long::compare);
            int count = values.size();
            long total = values.stream().mapToLong(Long::longValue).sum();
            return "{\"sumNs\":" + total + ",\"p50Ns\":" + values.get((count - 1) / 2)
                    + ",\"p95Ns\":" + values.get((count * 95 - 1) / 100) + ",\"maxNs\":" + values.getLast() + "}";
        }

        String json() {
            return "{\"perSave\":" + java.util.Arrays.toString(perSave)
                    + ",\"execution\":{\"server\":" + onServer + ",\"other\":" + offServer + ",\"unknown\":" + unknown + "}"
                    + ",\"queue\":" + times(queue) + ",\"work\":" + times(work)
                    + ",\"deflateNs\":" + deflate + ",\"inputBytes\":" + bytes + "}";
        }
    }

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
        if (profileStages) recording.enable(STAGE_EVENT).withoutThreshold().withoutStackTrace();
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
            if (type.endsWith(".MoonriseRegionFileIO")
                    && (method.getName().equals("flush") || method.getName().equals("partialFlush"))) return "flush";
            if (type.endsWith(".PaletteReadoutCache")) return "readout";
            if (type.endsWith(".SimpleBitStorage") || type.endsWith(".NativeEngine")) return "packing";
            if (type.startsWith("java.util.zip.")) return "compression";
            if (type.startsWith("net.minecraft.nbt.")) return "nbt";
            if (type.startsWith("com.mojang.serialization.")) return "codec";
            if (type.endsWith(".RegionFile")) return "region";
            if (type.endsWith(".SerializableChunkData")) return "chunk";
            if (type.endsWith(".NewChunkHolder")) return "holder";
        }
        // Keep the existing codec and storage attribution above. Classify the
        // remaining samples from neighbour generation without exporting stacks.
        for (var frame : event.getStackTrace().getFrames()) {
            var method = frame.getMethod();
            if (method == null) continue;
            String type = method.getType().getName();
            if (type.startsWith("net.minecraft.world.level.levelgen.")) return "worldgen";
            if (type.contains(".starlight.") || type.startsWith("net.minecraft.world.level.lighting.")) return "lighting";
            if (type.startsWith("ca.spottedleaf.moonrise.patches.chunk_system.")) return "chunkSystem";
            if (type.startsWith("net.minecraft.world.level.chunk.")) return "chunk";
            if (type.startsWith("net.minecraft.world.entity.")) return "entity";
        }
        return "other";
    }

    String finish() throws IOException {
        recording.stop();
        var path = Files.createTempFile("mcprobe-", ".jfr");
        var samples = new TreeMap<String, Integer>();
        var stages = new TreeMap<String, StageStats>();
        long[] pauses = new long[ticks.size()];
        try {
            recording.dump(path);
            try (var file = new RecordingFile(path)) {
                while (file.hasMoreEvents()) {
                    var event = file.readEvent();
                    String name = event.getEventType().getName();
                    if (name.equals("jdk.GCPhasePause")) {
                        for (int i = 0; i < ticks.size(); ++i) {
                            Tick tick = ticks.get(i);
                            pauses[i] += overlap(tick.end.minusNanos(tick.durationNs), tick.end,
                                    event.getStartTime(), event.getEndTime());
                        }
                    }
                    for (int i = 0; i < windows.size(); ++i) {
                        Window w = windows.get(i);
                        if (event.getEndTime().isBefore(w.from) || !event.getStartTime().isBefore(w.to)) continue;
                        if (name.equals(STAGE_EVENT)) {
                            if (!event.getStartTime().isBefore(w.from) && !event.getEndTime().isAfter(w.to)) {
                                stages.computeIfAbsent(event.getString("stage"), k -> new StageStats()).add(event, i, serverThread);
                            }
                            break;
                        }
                        if (name.equals("jdk.ExecutionSample")) {
                            samples.merge(category(event), 1, Integer::sum);
                            break;
                        }
                        long overlap = overlap(w.from, w.to, event.getStartTime(), event.getEndTime());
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
        String timings = stages.entrySet().stream().map(e -> "\"" + e.getKey() + "\":" + e.getValue().json())
                .collect(Collectors.joining(","));
        return "{\"tickNs\":" + java.util.Arrays.toString(ticks.stream().mapToLong(Tick::durationNs).toArray())
                + ",\"tickGcNs\":" + java.util.Arrays.toString(pauses)
                + ",\"saves\":[" + windows.stream().map(Window::json).collect(Collectors.joining(","))
                + "],\"samples\":{" + counts + "}" + (profileStages ? ",\"stages\":{" + timings + "}" : "") + "}";
    }

    @Override public void close() {
        recording.close();
    }
}
