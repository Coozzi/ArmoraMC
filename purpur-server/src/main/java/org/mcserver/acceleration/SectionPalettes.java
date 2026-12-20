package org.mcserver.acceleration;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/** One entry per palette kind, scoped to a chunk or an optional live flush batch. */
public final class SectionPalettes {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.sectionNbt");
    public static final boolean COMPACT = Boolean.getBoolean("armoramc.compactNbt");
    private static final boolean FLUSH_ONLY = Boolean.getBoolean("armoramc.flushSectionNbt");
    private static final boolean SHARE = Boolean.getBoolean("armoramc.shareFlushPalettes");
    private static final boolean TRACK = Boolean.getBoolean("armoramc.trackSectionNbt");
    private static final LongAdder reads = new LongAdder(), writes = new LongAdder();
    private static final LongAdder sharedHits = new LongAdder();

    private SectionPalettes() {}

    /** Capture this decision on the main thread before handing off the snapshot. */
    public static boolean forLiveFlush(boolean flush, boolean shutdown, boolean emergency) {
        return FLUSH_ONLY && flush && !shutdown && !emergency;
    }

    public static long sharedHits() {
        return sharedHits.sum();
    }

    public static Batch newBatch(boolean flush, boolean shutdown, boolean emergency) {
        return SHARE && flush && !shutdown && !emergency ? new Batch() : null;
    }

    /** Passed with the work, never retained globally. Concurrent misses only redo codec work. */
    public static final class Batch {
        public final Slot blocks = new Slot();
        public final Slot biomes = new Slot();
    }

    public static final class Slot {
        private volatile Template last;
    }

    // Only immutable leaves cross task boundaries. Callers can edit every returned container.
    private record Template(Codec<?> codec, Object value, StringTag name, boolean compound) {
        static Template from(Codec<?> codec, Object value, CompoundTag tag) {
            Tag entry = tag.getListOrEmpty("palette").get(0);
            if (entry instanceof StringTag string) return new Template(codec, value, string, false);
            return new Template(codec, value, (StringTag) ((CompoundTag) entry).get("Name"), true);
        }

        // Match CompoundTag.copy's allocation for a one-key tag. Never share the map.
        private static CompoundTag singleton() {
            return COMPACT ? new CompoundTag(new Object2ObjectOpenHashMap<>(1, 0.8f)) : new CompoundTag();
        }

        CompoundTag materialize() {
            ListTag palette = new ListTag(new ArrayList<>(1));
            if (compound) {
                CompoundTag state = singleton();
                state.put("Name", name);
                palette.add(state);
            } else {
                palette.add(name);
            }
            CompoundTag result = singleton();
            result.put("palette", palette);
            return result;
        }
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
        private final Slot shared;
        private Template local;
        private Object previous;
        private CompoundTag encoded;

        public Writer(Codec<P> codec) {
            this(codec, null);
        }

        public Writer(Codec<P> codec, Slot shared) {
            this.codec = codec;
            this.shared = shared;
        }

        public void store(CompoundTag section, String key, P value) {
            if (value instanceof PalettedContainer<?> container && container.data.storage() instanceof ZeroBitStorage) {
                // Match the synchronization of PalettedContainer.pack, including a recheck after locking.
                synchronized (container) {
                    if (container.data.storage() instanceof ZeroBitStorage) {
                        Object single = value.get(0, 0, 0);
                        if (COMPACT || shared != null) {
                            Template hit = local;
                            if (hit == null || hit.value != single) {
                                hit = shared == null ? null : shared.last;
                                if (hit != null && hit.codec == codec && hit.value == single) {
                                    local = hit;
                                    if (TRACK) sharedHits.increment();
                                } else {
                                    section.store(key, codec, value);
                                    if (section.get(key) instanceof CompoundTag tag && simple(tag)) {
                                        local = Template.from(codec, single, tag);
                                        if (shared != null) shared.last = local;
                                    }
                                    return;
                                }
                            }
                            if (TRACK) writes.increment();
                            section.put(key, hit.materialize());
                            return;
                        }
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
