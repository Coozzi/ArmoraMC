package org.mcserver.acceleration;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/** One entry per palette kind, scoped to a single chunk parse or serialization. */
public final class SectionPalettes {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.sectionNbt");
    private static final boolean FLUSH_ONLY = Boolean.getBoolean("armoramc.flushSectionNbt");
    private static final boolean TRACK = Boolean.getBoolean("armoramc.trackSectionNbt");
    private static final LongAdder reads = new LongAdder(), writes = new LongAdder();

    private SectionPalettes() {}

    /** Capture this decision on the main thread before handing off the snapshot. */
    public static boolean forLiveFlush(boolean flush, boolean shutdown, boolean emergency) {
        return FLUSH_ONLY && flush && !shutdown && !emergency;
    }

    public static long[] counters() {
        return new long[] {reads.sum(), writes.sum()};
    }

    // Compare only the shallow canonical singleton forms. Keep properties, extra
    // fields, data arrays and partial decodes on the original codec path.
    private static boolean simple(CompoundTag tag) {
        if (tag.size() != 1 || !(tag.get("palette") instanceof ListTag list) || list.size() != 1) return false;
        Tag entry = list.get(0);
        return entry instanceof StringTag || (entry instanceof CompoundTag state
                && state.size() == 1 && state.get("Name") instanceof StringTag);
    }

    public static final class Reader<T> {
        private final Codec<PalettedContainer<T>> codec;
        private CompoundTag previous;
        private PalettedContainer<T> decoded;

        public Reader(Codec<PalettedContainer<T>> codec) {
            this.codec = codec;
        }

        public DataResult<PalettedContainer<T>> parse(CompoundTag tag) {
            boolean eligible = simple(tag);
            if (eligible && tag.equals(previous)) {
                if (TRACK) reads.increment();
                return DataResult.success(decoded.recreate());
            }
            var result = codec.parse(NbtOps.INSTANCE, tag);
            if (eligible && result.isSuccess()) {
                var value = result.getOrThrow();
                if (value.data.storage() instanceof ZeroBitStorage) {
                    previous = tag.copy();
                    decoded = value.recreate();
                }
            }
            return result;
        }
    }

    public static final class Writer<P extends PalettedContainerRO<?>> {
        private final Codec<P> codec;
        private Object previous;
        private CompoundTag encoded;

        public Writer(Codec<P> codec) {
            this.codec = codec;
        }

        public void store(CompoundTag section, String key, P value) {
            if (value instanceof PalettedContainer<?> container && container.data.storage() instanceof ZeroBitStorage) {
                // Match the synchronization of PalettedContainer.pack, including a recheck after locking.
                synchronized (container) {
                    if (container.data.storage() instanceof ZeroBitStorage) {
                        Object single = value.get(0, 0, 0);
                        if (encoded != null && single == previous) {
                            if (TRACK) writes.increment();
                            section.put(key, encoded.copy());
                            return;
                        }
                        section.store(key, codec, value);
                        if (section.get(key) instanceof CompoundTag tag && simple(tag)) {
                            encoded = tag.copy();
                            previous = single;
                        }
                        return;
                    }
                }
            }
            section.store(key, codec, value);
        }
    }
}
