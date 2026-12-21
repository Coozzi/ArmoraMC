package org.mcserver.test;

import java.nio.file.Path;
import java.util.Arrays;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** Check the disposable route's files captured before disconnect or shutdown. */
public final class FileRecovery {
    public static void main(String[] args) throws Exception {
        var level = NbtIo.readCompressed(Path.of(args[0]), NbtAccounter.create(16L << 20)).getCompoundOrEmpty("Data");
        var player = NbtIo.readCompressed(Path.of(args[1]), NbtAccounter.create(16L << 20));
        int version = level.getIntOr("DataVersion", -1);
        if (version < 1 || version != player.getIntOr("DataVersion", -1)
                || level.getLongOr("LastPlayed", 0L) <= 0 || !"world".equals(level.getStringOr("LevelName", "")))
            throw new AssertionError("Wrong level data or version");
        var pos = player.getListOrEmpty("Pos");
        if (!Arrays.equals(player.getIntArray("UUID").orElseThrow(), new int[] {0xdeaea73f, 0x02d337de, 0x98481aba, 0xa24659e7})
                || pos.size() != 3 || Math.floor(pos.getDoubleOr(0, -1)) != 640
                || Math.floor(pos.getDoubleOr(2, -1)) != 512
                || !"minecraft:overworld".equals(player.getStringOr("Dimension", "")))
            throw new AssertionError("Wrong player identity, dimension or route endpoint");
        System.out.println("PASS level and player endpoint");
    }
}
