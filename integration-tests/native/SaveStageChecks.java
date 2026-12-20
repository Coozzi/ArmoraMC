package org.mcserver.monitoring;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

/** Standalone JDK 25 regression test for the optional chunk save events. */
public final class SaveStageChecks {
    private static byte[] pack(byte[] data, boolean factory) throws Exception {
        var target = new ByteArrayOutputStream();
        int level = Boolean.getBoolean("armoramc.fastRegionDeflate") ? Deflater.BEST_SPEED : Deflater.DEFAULT_COMPRESSION;
        try (var reference = new Deflater(level);
             var scope = factory ? SaveQueue.enter(0, 0) : null;
             var out = factory ? SaveStage.regionDeflater(target)
                 : new BufferedOutputStream(new DeflaterOutputStream(target, reference))) {
            boolean direct = factory && Boolean.getBoolean("armoramc.compactNbt");
            if ((out instanceof BufferedOutputStream) == direct) throw new AssertionError("Wrong buffering policy");
            for (int offset = 0; offset < data.length; offset += 4095) {
                out.write(data, offset, Math.min(4095, data.length - offset));
            }
        }
        return target.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        boolean enabled = Boolean.getBoolean("armoramc.profileSaveStages");
        var file = Files.createTempFile("save-stage-test", ".jfr");
        try (var recording = new Recording()) {
            recording.enable("org.armoramc.SaveStage").withoutStackTrace().withoutThreshold();
            recording.start();
            int[] lengths = {0, 1, 8191, 8192, 8193, 32767, 32768, 32769, 131072};
            for (int size : lengths) {
                byte[] data = new byte[size];
                new Random(2662).nextBytes(data);
                byte[] expected = pack(data, false);
                SaveStage stage = SaveStage.create("encode");
                if ((stage != null) != enabled) throw new AssertionError("Unexpected recording state");
                SaveStage.queued(stage);
                try (SaveStage ignored = SaveStage.start(stage)) {
                    byte[] actual = pack(data, true);
                    if (!Arrays.equals(expected, actual)) throw new AssertionError("Wrong DEFLATE output at " + size);
                    try (var in = new InflaterInputStream(new ByteArrayInputStream(actual))) {
                        if (!Arrays.equals(data, in.readAllBytes())) throw new AssertionError("Round trip failed");
                    }
                }
                var stream = SaveStage.deflater(new ByteArrayOutputStream());
                try (stream) {
                    if (stream.getClass().isAnonymousClass()) throw new AssertionError("Trace leaked");
                    if (!SaveStage.FAST_DEFLATE && stream.getClass() != DeflaterOutputStream.class)
                        throw new AssertionError("Default stream changed");
                }
                try (var outside = SaveStage.regionDeflater(new ByteArrayOutputStream())) {
                    if (!(outside instanceof BufferedOutputStream)) throw new AssertionError("Chunk scope leaked");
                }
            }
            recording.stop();
            recording.dump(file);
            var events = RecordingFile.readAllEvents(file).stream()
                    .filter(e -> e.getEventType().getName().equals("org.armoramc.SaveStage")).toList();
            if (events.size() != (enabled ? lengths.length : 0)) throw new AssertionError("Missing events");
            for (int i = 0; i < events.size(); i++) {
                var e = events.get(i);
                if (e.getLong("inputBytes") != lengths[i] || e.getLong("queueNs") < 0
                        || e.getLong("deflateNs") <= 0 || e.getLong("deflateNs") > e.getDuration().toNanos()
                        || e.getStackTrace() != null) throw new AssertionError("Invalid counters at " + i);
            }
            System.out.println("PASS DEFLATE bytes and JFR counters, stages=" + enabled + " fast=" + SaveStage.FAST_DEFLATE);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
