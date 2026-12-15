import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Validate an actual sector crossing and rejection of incomplete or unsupported snapshots. */
public final class RegionFootprintChecks {
    private static byte[] compress(byte[] data, int level) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var deflater = new Deflater(level);
             var out = new DeflaterOutputStream(bytes, deflater)) {
            out.write(data);
        }
        return bytes.toByteArray();
    }

    private static void write(Path file, byte[] data, int type, int secondSlot) throws IOException {
        try (var region = new RandomAccessFile(file.toFile(), "rw")) {
            region.setLength(3 * 4096);
            region.writeInt(2 << 8 | 1);
            region.writeInt(secondSlot);
            region.seek(2 * 4096);
            region.writeInt(data.length + 1);
            region.writeByte(type);
            region.write(data);
        }
    }

    private static void reject(Path file, byte[] bytes, int type, int secondSlot) throws IOException {
        write(file, bytes, type, secondSlot);
        try {
            new RegionFootprint().read(file);
            throw new AssertionError("Invalid snapshot accepted");
        } catch (IOException expected) {
            // Invalid snapshots must never contribute a partial estimate.
        }
    }

    public static void main(String[] args) throws Exception {
        if (RegionFootprint.sectors(4091) != 1 || RegionFootprint.sectors(4092) != 2)
            throw new AssertionError("Missing five-byte header");
        try {
            RegionFootprint.sectors(255 * 4096 - 4);
            throw new AssertionError("External storage accepted");
        } catch (IOException expected) {}
        Path file = Files.createTempFile("region-footprint-", ".mca");
        try {
            // The precise boundary varies between JDK zlib builds.
            byte[] standard = null, fast = null;
            for (int length = 4000; length >= 2500; length -= 10) {
                byte[] block = new byte[length];
                new Random(2662).nextBytes(block);
                byte[] raw = new byte[block.length * 20];
                for (int i = 0; i < raw.length; i += block.length)
                    System.arraycopy(block, 0, raw, i, block.length);
                standard = compress(raw, Deflater.DEFAULT_COMPRESSION);
                if (standard.length <= 4091) {
                    fast = compress(raw, Deflater.BEST_SPEED);
                    if (fast.length > 4091) break;
                }
            }
            if (fast == null || fast.length <= 4091) throw new AssertionError("Invalid crossing fixture");
            write(file, standard, 2, 0);
            byte[] before = Files.readAllBytes(file);
            var estimate = new RegionFootprint();
            estimate.read(file);
            String result = estimate.report();
            if (!result.contains("\"defaultPayloadBytes\":" + standard.length + ",")
                    || !result.contains("\"fastPayloadBytes\":" + fast.length + ",")
                    || !result.contains("\"sectorDeltaBytes\":4096,\"largerSlots\":1,")
                    || !Arrays.equals(before, Files.readAllBytes(file))) throw new AssertionError(result);
            reject(file, standard, 2, 2 << 8 | 1);
            reject(file, standard, 2, 3 << 8 | 1);
            reject(file, standard, 130, 0);
            reject(file, Arrays.copyOf(standard, standard.length - 1), 2, 0);
            reject(file, Arrays.copyOf(standard, standard.length + 1), 2, 0);
            standard[0] ^= 1;
            reject(file, standard, 2, 0);
            System.out.println("PASS region footprint " + result);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
