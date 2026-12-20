package org.mcserver.test;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.InflaterInputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.mcserver.monitoring.SaveQueue;

/** Compare the real zlib writer inside and outside a Moonrise chunk task. */
public final class CompactNbtChecks {
    // Count only writes forwarded from the intermediate buffer. Large writes can bypass it.
    private static final class CopyCounter extends OutputStream {
        private byte[] intermediate;
        private long copied;

        @Override public void write(int value) { throw new AssertionError("Unexpected single-byte flush"); }
        @Override public void write(byte[] bytes, int offset, int length) {
            if (bytes == intermediate) copied += length;
        }

        long measure(CompoundTag... chunks) throws IOException {
            for (var chunk : chunks) {
                try (var out = new DataOutputStream(new BufferedOutputStream(this) {
                    { intermediate = buf; }
                })) {
                    NbtIo.write(chunk, out);
                }
            }
            return copied;
        }
    }

    private static void encode(CompoundTag tag, boolean chunk, ByteArrayOutputStream bytes) throws IOException {
        bytes.reset();
        try (var scope = chunk ? SaveQueue.enter(0, 0) : null;
             var stream = RegionFileVersion.VERSION_DEFLATE.wrap(bytes);
             var out = new DataOutputStream(stream)) {
            boolean direct = chunk && Boolean.getBoolean("armoramc.compactNbt");
            if (direct == (stream instanceof BufferedOutputStream)) throw new AssertionError("Incorrect scope");
            NbtIo.write(tag, out);
        }
    }

    private static void check(CompoundTag tag) throws IOException {
        var bytes = new ByteArrayOutputStream();
        encode(tag, false, bytes);
        byte[] expected = bytes.toByteArray();
        encode(tag, true, bytes);
        if (!Arrays.equals(expected, bytes.toByteArray())) throw new AssertionError("Changed zlib payload");
        try (var in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes.toByteArray())))) {
            if (!tag.equals(NbtIo.read(in, NbtAccounter.create(16L << 20))) || in.read() != -1)
                throw new AssertionError("Failed NBT round trip");
        }
    }

    public static void main(String[] args) throws IOException {
        var random = new Random(2662);
        for (int n : new int[] {0, 1, 8191, 8192, 8193, 32767, 32768, 32769, 131072}) {
            var tag = new CompoundTag();
            byte[] data = new byte[n];
            random.nextBytes(data);
            tag.putByteArray("BlockLight", data);
            tag.putString("name", "a\0\u2603");
            check(tag);
        }
        var chunks = new CompoundTag[8];
        try (var region = new RandomAccessFile(args[0], "r")) {
            for (int i = 0; i < chunks.length; ++i) {
                chunks[i] = TerrainRecovery.readChunk(region, i + 33, 32, false, new int[3]);
                check(chunks[i]);
            }
        }
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("Allocation counters unavailable");
        var bytes = new ByteArrayOutputStream(8192);
        long[] allocated = new long[2];
        for (int round = 0; round < 100; round++) {
            for (int i = 0; i < 2; i++) {
                int mode = (round + i) % 2;
                long before = bean.getCurrentThreadAllocatedBytes();
                for (CompoundTag chunk : chunks) encode(chunk, mode == 1, bytes);
                long delta = bean.getCurrentThreadAllocatedBytes() - before;
                if (round >= 50) allocated[mode] += delta;
            }
        }
        var small = new CompoundTag();
        small.putByteArray("BlockLight", new byte[1024]);
        check(small);
        long smallCopies = new CopyCounter().measure(small);
        if (smallCopies <= 1024) throw new AssertionError("Missing small-write buffer traffic");
        System.out.println("PASS 18 NBT payloads, intermediate bytes copied over 8 chunks=" + new CopyCounter().measure(chunks)
            + ", small tag=" + smallCopies
            + ", allocated bytes/chunk outside=" + allocated[0] / 400
            + " inside=" + allocated[1] / 400);
    }
}
