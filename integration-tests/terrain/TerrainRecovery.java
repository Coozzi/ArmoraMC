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
    private static String block(CompoundTag root, int index) throws IOException {
        return block(root, index, 19);
    }

    private static String block(CompoundTag root, int index, int sectionY) throws IOException {
        var sections = root.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); ++i) {
            CompoundTag section = sections.getCompoundOrEmpty(i);
            if (section.getIntOr("Y", -1) != sectionY) continue;
            var states = section.getCompoundOrEmpty("block_states");
            var palette = states.getListOrEmpty("palette");
            if (palette.isEmpty()) throw new IOException("Missing block palette");
            int id = 0;
            if (palette.size() > 1) {
                long[] words = states.getLongArray("data").orElseThrow();
                int bits = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
                int per = 64 / bits;
                if (words.length != (4096 + per - 1) / per) throw new IOException("Invalid section storage");
                id = (int)(words[index / per] >>> (index % per * bits)) & ((1 << bits) - 1);
            }
            // The 26.3 codec writes a resource ID directly for singleton states.
            var entry = palette.get(id);
            return entry instanceof CompoundTag tag ? tag.getStringOr("id", "") : entry.asString().orElseThrow();
        }
        throw new IOException("Missing marker section");
    }

    private static CompoundTag readChunk(RandomAccessFile region, int x, int z, boolean expectFastAllowed,
                                         int[] stats) throws IOException {
        region.seek(4L * ((x & 31) + 32 * (z & 31)));
        int entry = region.readInt();
        long offset = (entry >>> 8) * 4096L;
        int capacity = (entry & 255) * 4096;
        long fileLength = region.length();
        long available = Math.min(capacity, fileLength - offset);
        if (offset < 8192 || capacity == 0 || offset + 5 > fileLength)
            throw new IOException("Invalid region slot for " + x + "," + z
                + " offset=" + offset + " capacity=" + capacity + " fileLength=" + fileLength);
        region.seek(offset);
        int length = region.readInt() - 1;
        if (length < 2 || length > available - 5 || region.readUnsignedByte() != 2)
            throw new IOException("Expected inline zlib for " + x + "," + z
                + " length=" + length + " available=" + available);
        byte[] data = new byte[length];
        region.readFully(data);
        int flag = (data[1] & 255) >>> 6;
        if (flag == 0) {
            if (!expectFastAllowed) throw new IOException("Unexpected fast zlib flag for " + x + "," + z);
            ++stats[0];
        } else if (flag != 2) {
            throw new IOException("Unexpected compression flag for " + x + "," + z);
        }
        stats[1] += length;
        stats[2] += capacity / 4096;
        try (var in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
            var root = NbtIo.read(in, NbtAccounter.create(16L << 20));
            if (in.read() != -1 || root.getIntOr("xPos", -1) != x || root.getIntOr("zPos", -1) != z)
                throw new IOException("Invalid chunk coordinates for " + x + "," + z);
            return root;
        }
    }

    public static void main(String[] args) throws IOException {
        if (args[1].equals("route")) {
            int[] stats = new int[3];
            try (var region = new RandomAccessFile(args[0], "r")) {
                for (int x = 33; x <= 40; ++x) {
                    var root = readChunk(region, x, 32, false, stats);
                    for (int local = 0; local < 16; ++local) {
                        String expected = (local & 1) == 0 ? "minecraft:air" : "minecraft:stone";
                        if (!expected.equals(block(root, (3 << 8) | (2 << 4) | local, 0))) {
                            throw new IOException("Bad route edit in chunk " + x + " at " + local);
                        }
                    }
                }
            }
            System.out.println("PASS route positions=128 bytes=" + stats[1] + " sectors=" + stats[2]);
            return;
        }
        boolean edits = args[1].equals("edits");
        boolean load = edits || args[1].equals("load");
        String[] colors = ("white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue "
            + "brown green red black").split(" ");
        boolean verifyNeighbors = args.length >= 3 && args[2].equals("--verify-neighbors");
        int[] stats = new int[3]; // fast, bytes, sectors
        int neighbors = 0;
        try (var region = new RandomAccessFile(args[0], "r")) {
            for (int i = 0; i < 96; i++) {
                int x = 1601 + 3 * (i % 10), z = 1601 + 3 * (i / 10);
                var root = readChunk(region, x, z, true, stats);
                String expected = ((i & 1) == 0) != load ? "minecraft:granite" : "minecraft:bricks";
                if (edits) {
                    for (int zLocal = 0; zLocal < 16; ++zLocal) {
                        for (int xLocal = 0; xLocal < 16; ++xLocal) {
                            String want = (zLocal & 1) == 0 ? "minecraft:" + colors[xLocal] + "_concrete" : "minecraft:air";
                            String got = block(root, 4 * 256 + zLocal * 16 + xLocal);
                            if (!want.equals(got)) throw new IOException("Edit mismatch " + i + " got " + got);
                        }
                    }
                }
                String actual = block(root, 5 + 16 * 7);
                if (!actual.equals(expected)) throw new IOException("Marker mismatch " + i + " got " + actual);
            }
            if (verifyNeighbors) {
                boolean[] isMarker = new boolean[1024];
                for (int i = 0; i < 96; i++) {
                    int x = 1601 + 3 * (i % 10), z = 1601 + 3 * (i / 10);
                    isMarker[(x & 31) + 32 * (z & 31)] = true;
                }
                int[] neighborStats = new int[3];
                for (int lz = 0; lz < 32; lz++) {
                    for (int lx = 0; lx < 32; lx++) {
                        int slot = lx + 32 * lz;
                        if (isMarker[slot]) continue;
                        region.seek(4L * slot);
                        if (region.readInt() == 0) continue;
                        int x = 1600 + lx, z = 1600 + lz;
                        var root = readChunk(region, x, z, true, neighborStats);
                        if (!"minecraft:full".equals(root.getStringOr("Status", ""))
                                || root.getListOrEmpty("sections").isEmpty()) {
                            throw new IOException("Invalid neighbor chunk " + x + "," + z);
                        }
                        ++neighbors;
                    }
                }
                if (neighbors < 96) throw new IOException("Too few untouched neighbor chunks: " + neighbors);
            }
        }
        String line = "TERRAIN_RECOVERED 96 " + stats[0] + " " + stats[1] + " " + stats[2];
        System.out.println(verifyNeighbors ? line + " " + neighbors : line);
    }
}
