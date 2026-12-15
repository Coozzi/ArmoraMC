package org.mcserver.monitoring;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

/** Standalone JDK 25 regression test for the optional chunk save events. */
public final class SaveStageChecks {
    private static byte[] pack(byte[] data, boolean profile) throws Exception {
        var target = new ByteArrayOutputStream();
        try (var out = new BufferedOutputStream(profile ? SaveStage.deflater(target) : new DeflaterOutputStream(target))) {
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
            int[] lengths = {0, 1, 8191, 8192, 8193, 131072};
            for (int size : lengths) {
                byte[] data = new byte[size];
                new Random(2662).nextBytes(data);
                byte[] expected = pack(data, false);
                SaveStage stage = SaveStage.create("encode");
                if ((stage != null) != enabled) throw new AssertionError("Unexpected recording state");
                SaveStage.queued(stage);
                try (SaveStage ignored = SaveStage.start(stage)) {
                    if (!Arrays.equals(expected, pack(data, true))) throw new AssertionError("Encoded bytes changed");
                }
                var stream = SaveStage.deflater(new ByteArrayOutputStream());
                try (stream) {
                    if (stream.getClass() != DeflaterOutputStream.class) throw new AssertionError("Trace leaked");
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
            System.out.println("PASS DEFLATE bytes and JFR counters, stages=" + enabled);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
