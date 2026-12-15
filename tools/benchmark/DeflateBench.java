import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** Offline comparison on MCProbe's 16 synthetic chunks. Never opens a running world. */
public final class DeflateBench {
    private static final int REPEATS = 16;
    private static final int WARMUP = 4;
    private static final int ROUNDS = 8;
    private static volatile long sink;

    private static byte[] inflate(byte[] data) throws IOException {
        try (var stream = new InflaterInputStream(new ByteArrayInputStream(data))) {
            byte[] decoded = stream.readNBytes(2_097_153);
            if (decoded.length == 0 || decoded.length > 2_097_152) throw new IOException("Invalid synthetic chunk size");
            return decoded;
        }
    }

    // The generated square starts at chunk 1600,1600, local coordinates 0..3.
    private static byte[][] read(String region) throws IOException {
        byte[][] chunks = new byte[16][];
        try (var file = new RandomAccessFile(region, "r")) {
            for (int i = 0; i < chunks.length; i++) {
                file.seek(4L * (i % 4 + 32 * (i / 4)));
                int entry = file.readInt();
                int offset = entry >>> 8;
                int sectors = entry & 255;
                if (offset < 2 || sectors == 0 || (offset + sectors) * 4096L > file.length())
                    throw new IOException("Incomplete synthetic region at slot " + i);
                file.seek(offset * 4096L);
                int size = file.readInt();
                if (size < 2 || size > sectors * 4096 - 4 || file.readUnsignedByte() != 2)
                    throw new IOException("Expected inline DEFLATE at slot " + i);
                byte[] data = new byte[size - 1];
                file.readFully(data);
                chunks[i] = inflate(data);
            }
        }
        return chunks;
    }

    private enum Mode {
        DEFAULT(false, Deflater.DEFAULT_COMPRESSION), RESET(true, Deflater.DEFAULT_COMPRESSION),
        FAST(false, Deflater.BEST_SPEED), FAST_RESET(true, Deflater.BEST_SPEED);

        final int level;
        final Deflater pooled;
        Mode(boolean reuse, int level) {
            this.level = level;
            pooled = reuse ? new Deflater(level) : null;
        }

        // One worker owns the reusable compressors for the lifetime of this JVM.
        byte[] compress(byte[] input) throws IOException {
            var target = new ByteArrayOutputStream(8192);
            Deflater compressor = pooled;
            if (compressor != null) compressor.reset();
            else if (this != DEFAULT) compressor = new Deflater(level);
            try {
                var stream = compressor == null ? new DeflaterOutputStream(target)
                        : new DeflaterOutputStream(target, compressor);
                try (var out = new BufferedOutputStream(stream)) {
                    for (int start = 0; start < input.length; start += 4096)
                        out.write(input, start, Math.min(4096, input.length - start));
                }
            } finally {
                if (compressor != null && pooled == null) compressor.end();
            }
            return target.toByteArray();
        }
    }

    private static long timed(Mode mode, byte[][] chunks) throws IOException {
        long check = 0;
        long start = System.nanoTime();
        for (int i = 0; i < REPEATS; i++) {
            for (byte[] chunk : chunks) {
                byte[] result = mode.compress(chunk);
                check += result.length + result[result.length - 1];
            }
        }
        long elapsed = System.nanoTime() - start;
        sink = check;
        return elapsed;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected MCProbe's disposable r.50.50.mca");
        byte[][] chunks = read(args[0]);
        Mode[] modes = Mode.values();
        long[][] times = new long[modes.length][ROUNDS];
        long[] bytes = new long[modes.length], sectors = new long[modes.length];
        var digest = MessageDigest.getInstance("SHA-256");
        long input = 0;
        try {
            for (byte[] chunk : chunks) {
                digest.update(chunk);
                input += chunk.length;
                byte[] normal = Mode.DEFAULT.compress(chunk), fast = Mode.FAST.compress(chunk);
                for (Mode mode : modes) {
                    byte[] result = mode.compress(chunk);
                    if (!Arrays.equals(chunk, inflate(result))
                            || !Arrays.equals(result, mode.level == Deflater.BEST_SPEED ? fast : normal))
                        throw new AssertionError("Output mismatch for " + mode);
                    bytes[mode.ordinal()] += result.length;
                    sectors[mode.ordinal()] += (result.length + 5 + 4095) / 4096;
                }
            }
            for (int round = 0; round < WARMUP + ROUNDS; round++) {
                for (int j = 0; j < modes.length; j++) {
                    int index = (j + round) % modes.length;
                    long elapsed = timed(modes[index], chunks);
                    if (round >= WARMUP) times[index][round - WARMUP] = elapsed;
                }
            }
        } finally {
            for (Mode mode : modes) if (mode.pooled != null) mode.pooled.end();
        }
        System.out.print("{\"schema\":\"armoramc.deflate.v1\",\"inputSha256\":\""
                + HexFormat.of().formatHex(digest.digest()) + "\",\"inputBytes\":" + input
                + ",\"chunks\":" + chunks.length + ",\"repeats\":" + REPEATS + ",\"modes\":{");
        for (Mode mode : modes) {
            int i = mode.ordinal();
            System.out.print((i == 0 ? "" : ",") + "\"" + mode + "\":{\"bytes\":" + bytes[i]
                    + ",\"sectors\":" + sectors[i] + ",\"ns\":" + Arrays.toString(times[i]) + "}");
        }
        System.out.println("}}");
    }
}
