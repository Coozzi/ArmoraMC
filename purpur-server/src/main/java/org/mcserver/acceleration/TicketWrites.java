package org.mcserver.acceleration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;

/** One per SavedDataStorage. Its existing future chain serializes writes to this file. */
public final class TicketWrites {
    private static final String MODE = System.getProperty("armoramc.ticketWrites", "control");
    private static final boolean SKIP = "skip".equals(MODE);
    private static final boolean COMPARE = SKIP || "observe".equals(MODE);
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackTicketWrites");
    public static final boolean ACTIVE = COMPARE || TRACK;
    private static final int LIMIT = 64 * 1024;
    private static final LongAdder identical = new LongAdder();
    private static final LongAdder skipped = new LongAdder();
    private static final LongAdder written = new LongAdder();
    private static final LongAdder failed = new LongAdder();
    private static final LongAdder compareNs = new LongAdder();
    private static final LongAdder writeNs = new LongAdder();

    private boolean lastWriteSucceeded;

    @FunctionalInterface
    public interface Encoder {
        void encode(OutputStream stream) throws IOException;
    }

    @FunctionalInterface
    public interface Writer {
        void write() throws IOException;
    }

    private static boolean matches(Path path, Encoder encoder) {
        long start = TRACK ? System.nanoTime() : 0;
        try {
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path)) return false;
            var bytes = new ByteArrayOutputStream(128);
            encoder.encode(bytes);
            if (bytes.size() == 0 || bytes.size() > LIMIT) return false;
            try (var input = Files.newInputStream(path)) {
                return Arrays.equals(bytes.toByteArray(), input.readNBytes(bytes.size() + 1));
            }
        } catch (IOException | SecurityException ignored) {
            // Unreadable or missing files always go through the original writer.
            return false;
        } finally {
            if (TRACK) compareNs.add(System.nanoTime() - start);
        }
    }

    public void save(Path path, int estimatedBytes, Encoder encoder, Writer writer) throws IOException {
        if (COMPARE && lastWriteSucceeded && estimatedBytes > 0 && estimatedBytes <= LIMIT && matches(path, encoder)) {
            if (TRACK) identical.increment();
            if (SKIP) {
                if (TRACK) skipped.increment();
                return;
            }
        }
        // A failed close can leave readable bytes without a successful sync.
        lastWriteSucceeded = false;
        long start = TRACK ? System.nanoTime() : 0;
        try {
            writer.write();
            lastWriteSucceeded = true;
        } finally {
            if (TRACK) {
                writeNs.add(System.nanoTime() - start);
                if (lastWriteSucceeded) written.increment();
                else failed.increment();
            }
        }
    }

    public static String status() {
        return (SKIP ? "skip" : COMPARE ? "observe" : "control") + " identical=" + identical.sum()
            + " skipped=" + skipped.sum() + " written=" + written.sum() + " failed=" + failed.sum()
            + " compareNs=" + compareNs.sum() + " writeNs=" + writeNs.sum();
    }
}
