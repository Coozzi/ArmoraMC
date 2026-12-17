package org.mcserver.test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.zip.InflaterInputStream;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** Inspect inline zlib chunks in stopped synthetic fixtures. Never writes a region. */
public final class PaletteCensus {
    public static void main(String[] args) throws IOException {
        if (args.length == 0) throw new IllegalArgumentException("Pass test region paths");
        var lengths = new TreeMap<Integer, Integer>();
        int chunks = 0, sections = 0, fourBit = 0, missing = 0;
        for (String file : args) {
            try (var region = new java.io.RandomAccessFile(Path.of(file).toFile(), "r")) {
                for (int slot = 0; slot < 1024; ++slot) {
                    region.seek(slot * 4L);
                    int entry = region.readInt();
                    if (entry == 0) continue;
                    long offset = (entry >>> 8) * 4096L;
                    int bytes = (entry & 255) * 4096;
                    if (offset < 8192 || bytes == 0 || offset + bytes > region.length()) {
                        throw new IOException("Invalid region allocation");
                    }
                    region.seek(offset);
                    int length = region.readInt();
                    if (length <= 1 || length > bytes - 4 || region.readUnsignedByte() != 2) {
                        throw new IOException("Expected inline zlib");
                    }
                    byte[] data = new byte[length - 1];
                    region.readFully(data);
                    try (var input = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
                        var root = NbtIo.read(input, NbtAccounter.create(16L << 20));
                        if (input.read() != -1) throw new IOException("Trailing NBT data");
                        ++chunks;
                        var list = root.getListOrEmpty("sections");
                        for (int i = 0; i < list.size(); ++i) {
                            var states = list.getCompoundOrEmpty(i).getCompoundOrEmpty("block_states");
                            int size = states.getListOrEmpty("palette").size();
                            if (size == 0) {
                                ++missing;
                                continue;
                            }
                            ++sections;
                            int words = states.getLongArray("data").map(a -> a.length).orElse(0);
                            lengths.merge(words, 1, Integer::sum);
                            if (size >= 2 && size <= 16 && words == 256) ++fourBit;
                        }
                    }
                }
            }
        }
        System.out.printf("regions=%d chunks=%d sections=%d missing=%d fourBit=%d words=%s%n",
                args.length, chunks, sections, missing, fourBit, lengths);
    }
}
