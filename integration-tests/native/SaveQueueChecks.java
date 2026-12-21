package org.mcserver.monitoring;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.zip.InflaterInputStream;

public final class SaveQueueChecks {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void roundTrip(boolean fast) throws IOException {
        byte[] data = new byte[65536];
        for (int i = 0; i < data.length; i++) data[i] = (byte)(i % 13);
        var bytes = new ByteArrayOutputStream();
        try (var stream = SaveStage.deflater(bytes)) {
            stream.write(data);
        }
        byte[] compressed = bytes.toByteArray();
        check(((compressed[1] & 255) >>> 6) == (fast ? 0 : 2));
        try (var input = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
            check(Arrays.equals(data, input.readAllBytes()));
        }
    }

    public static void main(String[] args) throws IOException {
        check(SaveQueue.TRACK);
        boolean enabled = SaveQueue.ENABLED;
        roundTrip(false);
        try (var outer = SaveQueue.enter(12, 10)) {
            roundTrip(enabled);
            check(!CompletableFuture.supplyAsync(() -> SaveQueue.fastDeflate(false)).join());
            try (var inner = SaveQueue.enter(12, 11)) {
                roundTrip(false);
            }
            check(SaveQueue.fastDeflate(false) == enabled);
            throw new IOException("simulated failure");
        } catch (IOException expected) {
            if (!"simulated failure".equals(expected.getMessage())) throw expected;
        }
        roundTrip(false);
        try (var idle = SaveQueue.enter(9, 10)) {
            roundTrip(false);
        }
        for (boolean serialize : new boolean[] {true, false}) {
            var timer = new SaveQueue.Timer();
            timer.queued();
            timer.started(serialize);
            if (serialize) timer.serialized();
        }
        check(SaveQueue.serializationNanos() > 0);
        check(SaveQueue.snapshotStatus().equals(" snapshots=0 snapshotNs=0"));
        SaveQueue.snapshot(System.nanoTime() - 1000);
        check(SaveQueue.snapshotStatus().matches(" snapshots=1 snapshotNs=[1-9][0-9]{3,}"));
        SaveQueue.drained(System.nanoTime());
        check(SaveQueue.status().matches((enabled ? "queue" : "default")
            + " serializations=1 serializeWaitNs=[0-9]+ encodes=1 encodeWaitNs=[0-9]+ busy=1 streams=4 fast="
            + (enabled ? 2 : 0) + " flushes=1 drainNs=[0-9]+"));
        boolean flush = Boolean.getBoolean("armoramc.flushDeflate");
        for (int mask = 0; mask < 8; mask++) {
            check(SaveQueue.useFlushDeflate((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0)
                  == (flush && mask == 1));
        }
        try (var live = SaveQueue.enter(1, 1, true)) {
            roundTrip(flush);
            check(!CompletableFuture.supplyAsync(() -> SaveQueue.fastDeflate(false)).join());
            try (var ordinary = SaveQueue.enter(1, 1, false)) {
                roundTrip(false);
            }
            roundTrip(flush);
        }
        roundTrip(false);
        System.out.println("PASS queue threshold, mixed levels, round trip, thread isolation and cleanup");
    }
}
