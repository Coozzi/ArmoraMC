import java.nio.file.Path;
import java.util.*;
import java.util.function.*;
import jdk.jfr.consumer.*;

/**
 * Splits JFR execution samples of a gameplay run by thread and by server work.
 * Usage: java tools/benchmark/TickProfile.java RECORDING.jfr [SKIP_SECONDS] [LENGTH_SECONDS]
 */
class TickProfile {
    /** First match from the outermost frame inwards wins, so nested work counts for its tick phase. */
    static final String[][] PHASES = {
        {"player packets", "ServerGamePacketListenerImpl.handle", "PacketProcessor.processQueuedPackets"},
        {"probe load", "GameplayProbe."},
        {"entity tracker", "ChunkMap.newTrackerTick", "ChunkMap.tick()", "ServerEntity.sendChanges", "newTrackerTick"},
        {"natural spawning", "NaturalSpawner."},
        {"entities", "ServerLevel.tickNonPassenger", "ServerLevel.tickPassenger", "EntityTickList."},
        {"block entities", "Level.tickBlockEntities"},
        {"random/scheduled ticks", "ServerLevel.tickChunk", "LevelTicks.tick"},
        {"player chunk sending", "RegionizedPlayerChunkLoader."},
        {"chunk system on main", "ChunkHolderManager.", "ChunkTaskScheduler.", "ChunkFullTask", "NewChunkHolder."},
        {"player tick", "ServerPlayer.doTick", "ServerPlayer.tick"},
        {"connections", "ServerConnectionListener.tick"},
        {"idle", "MinecraftServer.waitUntilNextTick", "LockSupport.park"},
    };

    static String frame(RecordedFrame f) {
        String type = f.getMethod().getType().getName();
        return type.substring(type.lastIndexOf('.') + 1) + "." + f.getMethod().getName();
    }

    static String phase(List<RecordedFrame> frames) {
        for (int i = frames.size() - 1; i >= 0; i--) {
            String name = frame(frames.get(i));
            for (String[] p : PHASES) for (int k = 1; k < p.length; k++) if (name.startsWith(p[k])) return p[0];
        }
        return "other";
    }

    static void top(String title, Map<String, Integer> counts, int total, int n) {
        System.out.println("\n" + title);
        counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(n)
            .forEach(e -> System.out.printf("%6.1f%%  %s%n", 100.0 * e.getValue() / total, e.getKey()));
    }

    public static void main(String[] args) throws Exception {
        long skip = args.length > 1 ? Long.parseLong(args[1]) : 0, length = args.length > 2 ? Long.parseLong(args[2]) : 1 << 30;
        Map<String, Integer> threads = new HashMap<>(), phases = new HashMap<>(), self = new HashMap<>(), incl = new HashMap<>();
        Map<String, Map<String, Integer>> selfOf = new HashMap<>(), alloc = new HashMap<>();
        int main = 0, all = 0;
        double pause = 0, longest = 0;
        int pauses = 0;
        java.time.Instant from = null, to = null;
        try (var file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                RecordedEvent e = file.readEvent();
                if (e.getEventType().getName().equals("jdk.JVMInformation"))
                    from = e.getInstant("jvmStartTime").plusSeconds(skip);
            }
        }
        to = from.plusSeconds(length);
        try (var file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                RecordedEvent e = file.readEvent();
                if (e.getStartTime().isBefore(from) || e.getStartTime().isAfter(to)) continue;
                String type = e.getEventType().getName();
                if (type.equals("jdk.GarbageCollection")) {
                    double ms = e.getDuration("sumOfPauses").toNanos() / 1e6;
                    pause += ms;
                    longest = Math.max(longest, ms);
                    pauses++;
                    continue;
                }
                if (type.equals("jdk.ObjectAllocationSample") && e.getStackTrace() != null) {
                    var thread = e.getThread();
                    boolean server = thread != null && "Server thread".equals(thread.getJavaName());
                    var frames = e.getStackTrace().getFrames();
                    String who = server ? "main: " + phase(frames) : "" + (thread == null ? null : thread.getJavaName()).replaceAll("\\d+", "N");
                    alloc.computeIfAbsent("all", k -> new HashMap<>()).merge(who, (int) (e.getLong("weight") >> 10), Integer::sum);
                    continue;
                }
                if (!type.equals("jdk.ExecutionSample") || e.getStackTrace() == null) continue;
                String thread = e.getThread("sampledThread").getJavaName();
                all++;
                threads.merge(thread.replaceAll("\\d+", "N"), 1, Integer::sum);
                if (!thread.equals("Server thread")) continue;
                main++;
                var frames = e.getStackTrace().getFrames();
                String phase = phase(frames);
                phases.merge(phase, 1, Integer::sum);
                self.merge(frame(frames.get(0)), 1, Integer::sum);
                Set<String> seen = new HashSet<>();
                for (var f : frames) if (seen.add(frame(f))) incl.merge(frame(f), 1, Integer::sum);
                var sub = selfOf.computeIfAbsent(phase, k -> new HashMap<>());
                for (String s : seen) sub.merge(s, 1, Integer::sum);
            }
        }
        System.out.printf("samples %d, server thread %d, GC pauses %d, total %.0f ms, longest %.1f ms%n", all, main, pauses, pause, longest);
        top("threads (Java samples)", threads, all, 15);
        top("server thread by phase", phases, main, 20);
        top("server thread, self", self, main, 25);
        top("server thread, inclusive", incl, main, 70);
        for (var e : phases.entrySet()) if (e.getValue() * 10 > main) top("inside " + e.getKey() + " (share of phase)", selfOf.get(e.getKey()), e.getValue(), 45);
        int sum = alloc.getOrDefault("all", Map.of()).values().stream().mapToInt(i -> i).sum();
        if (sum > 0) top("allocation by thread", alloc.get("all"), sum, 20);
    }
}
