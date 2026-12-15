package org.mcserver.monitoring;

import java.io.IOException;
import java.io.OutputStream;
import java.util.zip.DeflaterOutputStream;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/** Diagnostic event for one chunk task. Never records world names, coordinates or block data. */
@Name("org.armoramc.SaveStage")
@Enabled(false)
@StackTrace(false)
public final class SaveStage extends Event implements AutoCloseable {
    public static final boolean PROFILE = Boolean.getBoolean("armoramc.profileSaveStages");
    private static final ThreadLocal<SaveStage> ENCODING = new ThreadLocal<>();

    public String stage;
    @Timespan(Timespan.NANOSECONDS) public long queueNs;
    @Timespan(Timespan.NANOSECONDS) public long deflateNs;
    public long inputBytes;
    private transient volatile long enqueued;

    public static SaveStage create(String stage) {
        if (!PROFILE) return null;
        SaveStage event = new SaveStage();
        if (!event.isEnabled()) return null;
        event.stage = stage;
        return event;
    }

    public static void queued(SaveStage event) {
        if (event != null) event.enqueued = System.nanoTime();
    }

    public static SaveStage start(SaveStage event) {
        if (event != null) {
            if (event.enqueued != 0) event.queueNs = System.nanoTime() - event.enqueued;
            if (event.stage.equals("encode")) ENCODING.set(event);
            event.begin();
        }
        return event;
    }

    @Override public void close() {
        end();
        if (stage.equals("encode")) ENCODING.remove();
        commit();
    }

    /** Preserve the normal outer buffer and time the inner DEFLATE stream, including finalization. */
    public static DeflaterOutputStream deflater(OutputStream target) {
        SaveStage event = PROFILE ? ENCODING.get() : null;
        if (event == null) return new DeflaterOutputStream(target);
        return new DeflaterOutputStream(target) {
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                long start = System.nanoTime();
                try {
                    super.write(bytes, offset, length);
                    event.inputBytes += length;
                } finally {
                    event.deflateNs += System.nanoTime() - start;
                }
            }

            @Override public void close() throws IOException {
                long start = System.nanoTime();
                try {
                    super.close();
                } finally {
                    event.deflateNs += System.nanoTime() - start;
                }
            }
        };
    }
}
