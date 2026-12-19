package org.mcserver.acceleration;

import ca.spottedleaf.moonrise.common.list.ShortList;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.material.FluidState;

/** Optional primitive-histogram and Zig/NEON 4-bit block counting for LevelChunkSection. */
public final class BlockCounting {
    public static final boolean JAVA_HIST = Boolean.getBoolean("armoramc.javaBlockCount");
    public static final boolean NATIVE = Boolean.getBoolean("armoramc.nativeBlockCount");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackBlockCount");
    public static final boolean ACTIVE = JAVA_HIST || NATIVE;

    private static final LongAdder sections = new LongAdder();
    private static final LongAdder nativeHits = new LongAdder();
    private static final LongAdder javaHistHits = new LongAdder();
    private static final LongAdder fallbacks = new LongAdder();
    private static final LongAdder rtSections = new LongAdder();

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    public static final class Scratch {
        final int[] counts = new int[64];
        final BlockState[] states = new BlockState[64];
        final short[] tagged4 = new short[4096];
        final int[] tagged56 = new int[4096];
        final int[] firstSeen = new int[64];
        final int[] offsets = new int[64];
        final short[] ordered = new short[4096];

        public short nonEmpty;
        public short fluid;
        public short tickingBlock;
        public short tickingFluid;
        public short specialColliding;

        void resetCounters() {
            nonEmpty = 0;
            fluid = 0;
            tickingBlock = 0;
            tickingFluid = 0;
            specialColliding = 0;
        }
    }

    private BlockCounting() {}

    /** Returns {sections, nativeHits, javaHistHits, fallbacks, rtSections}. */
    public static long[] counters() {
        return new long[] {sections.sum(), nativeHits.sum(), javaHistHits.sum(), fallbacks.sum(), rtSections.sum()};
    }

    private static int countJava4(long[] raw, int rtMask, int[] counts, short[] tagged) {
        Arrays.fill(counts, 0, 16, 0);
        int rtOut = 0;
        if (rtMask == 0) {
            for (long word : raw) {
                long first = word & 15L;
                if (word == first * 0x1111111111111111L) {
                    counts[(int) first] += 16;
                    continue;
                }
                long v = word;
                for (int j = 0; j < 16; j++) {
                    counts[(int) (v & 15L)]++;
                    v >>>= 4;
                }
            }
            return 0;
        }
        int base = 0;
        for (long word : raw) {
            long first = word & 15L;
            if (word == first * 0x1111111111111111L) {
                int id = (int) first;
                counts[id] += 16;
                if (((rtMask >>> id) & 1) != 0) {
                    int tag = id << 12;
                    for (int j = 0; j < 16; j++) {
                        tagged[rtOut++] = (short) (tag | (base + j));
                    }
                }
                base += 16;
                continue;
            }
            long v = word;
            for (int j = 0; j < 16; j++) {
                int id = (int) (v & 15L);
                counts[id]++;
                if (((rtMask >>> id) & 1) != 0) {
                    tagged[rtOut++] = (short) ((id << 12) | (base + j));
                }
                v >>>= 4;
            }
            base += 16;
        }
        return rtOut;
    }

    private static int countJava56(long[] raw, int bits, int slots, long rtMask, int[] counts, int[] tagged) {
        Arrays.fill(counts, 0, slots, 0);
        long mask = (1L << bits) - 1L;
        int valuesPerLong = 64 / bits;
        int rtOut = 0;
        int index = 0;
        if (rtMask == 0L) {
            for (long word : raw) {
                long v = word;
                int limit = Math.min(valuesPerLong, 4096 - index);
                for (int li = 0; li < limit; li++) {
                    counts[(int) (v & mask)]++;
                    v >>>= bits;
                }
                index += limit;
            }
            return 0;
        }
        for (long word : raw) {
            long v = word;
            int limit = Math.min(valuesPerLong, 4096 - index);
            for (int li = 0; li < limit; li++) {
                int id = (int) (v & mask);
                counts[id]++;
                if (((rtMask >>> id) & 1L) != 0L) {
                    tagged[rtOut++] = (id << 12) | (index + li);
                }
                v >>>= bits;
            }
            index += limit;
        }
        return rtOut;
    }

    /**
     * Recomputes counters and tickingBlocks for a mixed SimpleBitStorage (bits <= 6, size == 4096).
     * Returns thread-local Scratch containing the 5 short counters, or null to fall back to Moonrise.
     */
    public static Scratch recalcMixed(SimpleBitStorage storage, Palette<BlockState> palette, ShortList tickingBlocks) {
        int bits = storage.getBits();
        if (bits > 6 || storage.getSize() != 4096) {
            if (TRACK) fallbacks.increment();
            return null;
        }
        if (TRACK) sections.increment();

        int slots = 1 << bits;
        int paletteSize = palette.getSize();
        int validLimit = Math.min(paletteSize, slots);
        Scratch s = SCRATCH.get();
        s.resetCounters();

        BlockState[] states = s.states;
        int[] counts = s.counts;
        long rtMask = 0L;
        for (int id = 0; id < validLimit; id++) {
            BlockState state = palette.valueFor(id);
            states[id] = state;
            if (!state.isAir() && state.isRandomlyTicking()) {
                rtMask |= (1L << id);
            }
        }

        long[] raw = storage.getRaw();
        int rtCount;
        boolean used4 = bits == 4;
        if (used4) {
            int rtMask4 = (int) rtMask;
            int nativeRt = NATIVE ? NativeEngine.INSTANCE.count4(raw, rtMask4, counts, s.tagged4) : -1;
            if (nativeRt >= 0) {
                rtCount = nativeRt;
                if (TRACK) nativeHits.increment();
            } else {
                rtCount = countJava4(raw, rtMask4, counts, s.tagged4);
                if (nativeRt == -2) {
                    NativeEngine.INSTANCE.verifyCount4(raw, rtMask4, counts, s.tagged4, rtCount);
                }
                if (TRACK) {
                    if (JAVA_HIST) javaHistHits.increment();
                    else fallbacks.increment();
                }
            }
        } else {
            if (!JAVA_HIST) {
                if (TRACK) fallbacks.increment();
                return null;
            }
            rtCount = countJava56(raw, bits, slots, rtMask, counts, s.tagged56);
            if (TRACK) javaHistHits.increment();
        }

        // Preserve exact MissingPaletteEntryException semantics before mutating tickingBlocks.
        for (int id = paletteSize; id < slots; id++) {
            if (counts[id] != 0) {
                palette.valueFor(id);
            }
        }

        for (int id = 0; id < validLimit; id++) {
            int c = counts[id];
            if (c == 0) continue;
            BlockState state = states[id];
            if (state.isAir()) continue;
            if (CollisionUtil.isSpecialCollidingBlock(state)) {
                s.specialColliding += (short) c;
            }
            s.nonEmpty += (short) c;
            if (state.isRandomlyTicking()) {
                s.tickingBlock += (short) c;
            }
            FluidState fluid = state.getFluidState();
            if (!fluid.isEmpty()) {
                s.fluid += (short) c;
                if (fluid.isRandomlyTicking()) {
                    s.tickingFluid += (short) c;
                }
            }
        }

        if (rtCount > 0) {
            if (TRACK) rtSections.increment();
            tickingBlocks.setMinCapacity(Math.min(rtCount * 3 / 2, 4096));
            int rtDistinct = Long.bitCount(rtMask);
            if (rtDistinct == 1) {
                if (used4) {
                    short[] tagged = s.tagged4;
                    for (int k = 0; k < rtCount; k++) {
                        tickingBlocks.add((short) (tagged[k] & 0x0FFF));
                    }
                } else {
                    int[] tagged = s.tagged56;
                    for (int k = 0; k < rtCount; k++) {
                        tickingBlocks.add((short) (tagged[k] & 0x0FFF));
                    }
                }
            } else {
                // Reconstruct Moonrise's first-seen palette-ID grouping order identically.
                int[] firstSeen = s.firstSeen;
                int[] offsets = s.offsets;
                short[] ordered = s.ordered;
                long seenMask = 0L;
                int seenCount = 0;
                if (used4) {
                    short[] tagged = s.tagged4;
                    for (int k = 0; k < rtCount; k++) {
                        int id = (tagged[k] & 0xFFFF) >>> 12;
                        long bit = 1L << id;
                        if ((seenMask & bit) == 0L) {
                            seenMask |= bit;
                            firstSeen[seenCount++] = id;
                        }
                    }
                    int pos = 0;
                    for (int i = 0; i < seenCount; i++) {
                        int id = firstSeen[i];
                        offsets[id] = pos;
                        pos += counts[id];
                    }
                    for (int k = 0; k < rtCount; k++) {
                        int entry = tagged[k] & 0xFFFF;
                        int id = entry >>> 12;
                        ordered[offsets[id]++] = (short) (entry & 0x0FFF);
                    }
                } else {
                    int[] tagged = s.tagged56;
                    for (int k = 0; k < rtCount; k++) {
                        int id = tagged[k] >>> 12;
                        long bit = 1L << id;
                        if ((seenMask & bit) == 0L) {
                            seenMask |= bit;
                            firstSeen[seenCount++] = id;
                        }
                    }
                    int pos = 0;
                    for (int i = 0; i < seenCount; i++) {
                        int id = firstSeen[i];
                        offsets[id] = pos;
                        pos += counts[id];
                    }
                    for (int k = 0; k < rtCount; k++) {
                        int entry = tagged[k];
                        int id = entry >>> 12;
                        ordered[offsets[id]++] = (short) (entry & 0x0FFF);
                    }
                }
                for (int k = 0; k < rtCount; k++) {
                    tickingBlocks.add(ordered[k]);
                }
            }
        }
        return s;
    }
}
