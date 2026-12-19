package org.mcserver.test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.zip.InflaterInputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** Fresh JVM. Read the region captured before stop, never the server's final save. */
public final class TerrainRecovery {
    private static String marker(CompoundTag root) throws IOException {
        var sections = root.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); ++i) {
            CompoundTag section = sections.getCompoundOrEmpty(i);
            if (section.getIntOr("Y", -1) != 19) continue;
            var states = section.getCompoundOrEmpty("block_states");
            var palette = states.getListOrEmpty("palette");
            if (palette.isEmpty()) throw new IOException("Missing block palette");
            int id = 0;
            if (palette.size() > 1) {
                long[] words = states.getLongArray("data").orElseThrow();
                int bits = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
                int per = 64 / bits;
                if (words.length != (4096 + per - 1) / per) throw new IOException("Invalid section storage");
                int index = 5 + 16 * 7; // local Y = 0 at Y=304
                id = (int)(words[index / per] >>> (index % per * bits)) & ((1 << bits) - 1);
            }
            // The 26.3 codec writes a resource ID directly for singleton states.
            var entry = palette.get(id);
            return entry instanceof CompoundTag tag ? tag.getStringOr("id", "") : entry.asString().orElseThrow();
        }
        throw new IOException("Missing marker section");
    }

    public static void main(String[] args) throws IOException {
        boolean load = args[1].equals("load");
        int fast = 0, bytes = 0, sectors = 0;
        try (var region = new RandomAccessFile(args[0], "r")) {
            for (int i = 0; i < 96; i++) {
                int x = 1601 + 3 * (i % 10), z = 1601 + 3 * (i / 10);
                region.seek(4L * ((x & 31) + 32 * (z & 31)));
                int entry = region.readInt();
                long offset = (entry >>> 8) * 4096L;
                int capacity = (entry & 255) * 4096;
                if (offset < 8192 || capacity == 0 || offset + capacity > region.length())
                    throw new IOException("Invalid region slot");
                region.seek(offset);
                int length = region.readInt() - 1;
                if (length < 2 || length > capacity - 5 || region.readUnsignedByte() != 2)
                    throw new IOException("Expected inline zlib");
                byte[] data = new byte[length];
                region.readFully(data);
                int flag = (data[1] & 255) >>> 6;
                if (flag == 0) ++fast;
                else if (flag != 2) throw new IOException("Unexpected compression flag");
                bytes += length;
                sectors += capacity / 4096;
                try (var in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
                    var root = NbtIo.read(in, NbtAccounter.create(16L << 20));
                    String expected = ((i & 1) == 0) != load ? "minecraft:granite" : "minecraft:bricks";
                    if (in.read() != -1 || root.getIntOr("xPos", -1) != x || root.getIntOr("zPos", -1) != z)
                        throw new IOException("Invalid chunk " + i);
                    String actual = marker(root);
                    if (!actual.equals(expected)) throw new IOException("Marker mismatch " + i + " got " + actual);
                }
            }
        }
        System.out.println("TERRAIN_RECOVERED 96 " + fast + " " + bytes + " " + sectors);
    }
}
