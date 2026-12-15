import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.zip.DeflaterOutputStream;

/** Build a tiny region fixture with the same slot layout as MCProbe. */
public final class DeflateBenchChecks {
    public static void main(String[] args) throws Exception {
        var region = Files.createTempFile("deflate-bench-", ".mca");
        try {
            try (var file = new RandomAccessFile(region.toFile(), "rw")) {
                file.setLength(18 * 4096);
                for (int i = 0; i < 16; i++) {
                    file.seek(4L * (i % 4 + 32 * (i / 4)));
                    file.writeInt(((2 + i) << 8) | 1);
                    file.seek((2L + i) * 4096);
                    var target = new ByteArrayOutputStream();
                    try (var out = new DeflaterOutputStream(target)) {
                        out.write(i);
                        out.write(new byte[4090 + i]);
                    }
                    file.writeInt(1 + target.size());
                    file.writeByte(2);
                    file.write(target.toByteArray());
                }
            }
            String[] input = { region.toString() };
            DeflateBench.main(input);
            try (var file = new RandomAccessFile(region.toFile(), "rw")) {
                file.seek(2 * 4096 + 4);
                file.writeByte(3);
            }
            try {
                DeflateBench.main(input);
                throw new AssertionError("Accepted a non-DEFLATE slot");
            } catch (java.io.IOException expected) {
                if (!expected.getMessage().contains("Expected inline DEFLATE")) throw expected;
            }
        } finally {
            Files.deleteIfExists(region);
        }
    }
}
