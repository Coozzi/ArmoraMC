package org.mcserver.acceleration;

import ca.spottedleaf.moonrise.patches.fast_palette.FastHashMapPalette;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.PaletteResize;
import net.minecraft.world.level.chunk.PalettedContainer.Data;

/** Only called from synchronized onResize, before publication of the fresh destination. */
public final class PaletteGrowth {
    private static final boolean NATIVE = Boolean.getBoolean("armoramc.nativePaletteGrowth");
    private static final boolean JAVA = Boolean.getBoolean("armoramc.javaPaletteGrowth");
    private static final boolean TRACK = Boolean.getBoolean("armoramc.trackPaletteGrowth");
    public static final boolean ACTIVE = NATIVE || JAVA || TRACK;
    private static final LongAdder eligible = new LongAdder();
    private static final ThreadLocal<Scratch> LOCAL = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final int[] order = new int[16];
        final long[] words = new long[342];
    }

    private PaletteGrowth() {}

    public static long eligibleCalls() { return eligible.sum(); }

    public static <T> boolean tryCopy(Data<T> old, Data<T> next) {
        if (!(old.storage() instanceof SimpleBitStorage src) || src.getBits() != 4 || src.getSize() != 4096
            || !(next.storage() instanceof SimpleBitStorage dst) || dst.getBits() != 5 || dst.getSize() != 4096
            || src.getRaw().length != 256 || dst.getRaw().length != 342
            || !(old.palette() instanceof FastHashMapPalette<?>) || old.palette().getSize() != 16
            || !(next.palette() instanceof FastHashMapPalette<?>) || next.palette().getSize() != 0) return false;
        if (TRACK) eligible.increment();
        if (!NATIVE) {
            if (!JAVA) return false;
            copyJava(old, next, src.getRaw(), dst.getRaw());
            return true;
        }

        NativeEngine engine = NativeEngine.INSTANCE;
        NativeEngine.Mode mode = engine.growthMode();
        if (mode == NativeEngine.Mode.OFF) return false;
        // A serialized palette can contain duplicate object identities. Zig only sees
        // numeric IDs, so leave merging those entries to the original copyFrom.
        for (int i = 1; i < 16; ++i) {
            T value = old.palette().valueFor(i);
            for (int j = 0; j < i; ++j) if (old.palette().valueFor(j) == value) return false;
        }
        Scratch tmp = LOCAL.get();
        int count = engine.grow4(src.getRaw(), tmp.words, tmp.order);
        if (count == 0) return false;
        if (mode == NativeEngine.Mode.SHADOW) {
            next.copyFrom(old.palette(), old.storage());
            boolean match = next.palette().getSize() == count && Arrays.equals(tmp.words, dst.getRaw());
            for (int i = 0; match && i < count; ++i)
                match = next.palette().valueFor(i) == old.palette().valueFor(tmp.order[i]);
            if (!match) engine.growthMismatch();
        } else {
            PaletteResize<T> noResize = PaletteResize.noResizeExpected();
            for (int i = 0; i < count; ++i) next.palette().idFor(old.palette().valueFor(tmp.order[i]), noResize);
            System.arraycopy(tmp.words, 0, dst.getRaw(), 0, 342);
        }
        return true;
    }

    private static <T> void copyJava(Data<T> old, Data<T> next, long[] src, long[] dst) {
        // At most 16 live IDs, so the entire remap fits in a single register.
        PaletteResize<T> noResize = PaletteResize.noResizeExpected();
        long map = 0, packed = 0;
        int seen = 0, shift = 0, index = 0;
        for (long word : src) {
            for (int i = 0; i < 16; ++i, word >>>= 4) {
                int id = (int) word & 15;
                if ((seen & (1 << id)) == 0) {
                    int mapped = next.palette().idFor(old.palette().valueFor(id), noResize);
                    map |= (long) mapped << (id * 4);
                    seen |= 1 << id;
                }
                packed |= ((map >>> (id * 4)) & 15L) << shift;
                if ((shift += 5) == 60) {
                    dst[index++] = packed;
                    shift = 0;
                    packed = 0;
                }
            }
        }
        dst[index] = packed; // Four trailing entries, high 44 bits clear.
    }
}
