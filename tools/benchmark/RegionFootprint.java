import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashSet;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

/** Estimate inline region storage using the same decoded bytes at both compression levels. */
public final class RegionFootprint {
    private static final int SECTOR = 4096;
    private static final int MAX_DECODED = 16 * 1024 * 1024;
    private long chunks, larger, smaller;
    private long defaultBytes, fastBytes, defaultSectors, fastSectors;

    // Four bytes of length and one byte of compression type precede the payload.
    static int sectors(long payload) throws IOException {
        if (payload <= 0 || payload > 255L * SECTOR - 5)
            throw new IOException("Cannot estimate an external chunk");
        return (int) ((payload + 5 + SECTOR - 1) / SECTOR);
    }

    private void compare(byte[] encoded) throws IOException, DataFormatException {
        try (var decoder = new Inflater();
             var normal = new Deflater();
             var fast = new Deflater(Deflater.BEST_SPEED);
             var a = new DeflaterOutputStream(OutputStream.nullOutputStream(), normal);
             var b = new DeflaterOutputStream(OutputStream.nullOutputStream(), fast)) {
            decoder.setInput(encoded);
            byte[] buffer = new byte[8192];
            while (!decoder.finished()) {
                int count = decoder.inflate(buffer);
                if (count == 0 && !decoder.finished()) throw new IOException("Incomplete DEFLATE stream");
                if (decoder.getBytesWritten() > MAX_DECODED) throw new IOException("Chunk exceeds 16 MiB");
                a.write(buffer, 0, count);
                b.write(buffer, 0, count);
            }
            if (decoder.getBytesWritten() == 0 || decoder.getRemaining() != 0)
                throw new IOException("Empty chunk or trailing data");
            a.finish();
            b.finish();
            int before = sectors(normal.getBytesWritten());
            int after = sectors(fast.getBytesWritten());
            defaultBytes += normal.getBytesWritten();
            fastBytes += fast.getBytesWritten();
            defaultSectors += before;
            fastSectors += after;
            if (after > before) larger++;
            if (after < before) smaller++;
            chunks++;
        }
    }

    void read(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !path.toString().endsWith(".mca"))
            throw new IOException("Expected a regular .mca file");
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            long length = file.length();
            if (length < 2L * SECTOR || length % SECTOR != 0) throw new IOException("Invalid region size");
            var occupied = new BitSet();
            for (int i = 0; i < 1024; i++) {
                file.seek(4L * i);
                int slot = file.readInt();
                if (slot == 0) continue;
                int start = slot >>> 8;
                int count = slot & 255;
                int next = occupied.nextSetBit(start);
                if (start < 2 || count == 0 || (start + count) * (long) SECTOR > length
                        || (next >= 0 && next < start + count)) throw new IOException("Invalid region allocation");
                occupied.set(start, start + count);
                file.seek((long) start * SECTOR);
                int size = file.readInt();
                if (size < 2 || size > count * SECTOR - 4 || file.readUnsignedByte() != 2)
                    throw new IOException("Expected inline DEFLATE chunks only");
                byte[] encoded = new byte[size - 1];
                file.readFully(encoded);
                compare(encoded);
            }
        } catch (DataFormatException invalid) {
            throw new IOException("Invalid zlib payload", invalid);
        }
    }

    String report() throws IOException {
        if (chunks == 0) throw new IOException("No chunks to compare");
        return "{\"schema\":\"armoramc.region-footprint.v1\",\"chunks\":" + chunks
                + ",\"defaultPayloadBytes\":" + defaultBytes + ",\"fastPayloadBytes\":" + fastBytes
                + ",\"defaultSectors\":" + defaultSectors + ",\"fastSectors\":" + fastSectors
                + ",\"sectorDeltaBytes\":" + (fastSectors - defaultSectors) * SECTOR
                + ",\"largerSlots\":" + larger + ",\"smallerSlots\":" + smaller + "}";
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) throw new IllegalArgumentException("Pass region files from a stopped world copy");
        var seen = new HashSet<Path>();
        var estimate = new RegionFootprint();
        for (String arg : args) {
            Path path = Path.of(arg);
            if (!seen.add(path.toRealPath())) throw new IOException("Duplicate region file");
            estimate.read(path);
        }
        System.out.println(estimate.report());
    }
}
