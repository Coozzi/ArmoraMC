package org.mcserver.acceleration;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Logger;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/**
 * Opt-in direct NBT decoder for canonical block_states and biomes sections,
 * bypassing DFU RecordCodecBuilder, NbtOps, and LongStream allocations.
 * Any non-canonical, unknown, extra, preset, or malformed input returns null to fall back to DFU.
 */
public final class DirectSectionDecode {
    private static final Logger LOG = Logger.getLogger("ArmoraMC");
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.directSectionDecode");
    public static final boolean SHADOW = Boolean.getBoolean("armoramc.directSectionDecodeShadow");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackDirectSectionDecode");
    public static final boolean ACTIVE = ENABLED || SHADOW;

    private static final AtomicBoolean SHADOW_OK = new AtomicBoolean(true);
    private static final LongAdder blockHits = new LongAdder();
    private static final LongAdder blockFallbacks = new LongAdder();
    private static final LongAdder biomeHits = new LongAdder();
    private static final LongAdder biomeFallbacks = new LongAdder();
    private static final LongAdder shadowChecks = new LongAdder();
    private static final LongAdder shadowMismatches = new LongAdder();

    private DirectSectionDecode() {}

    public static boolean isShadowOk() {
        return SHADOW_OK.get();
    }

    /** Returns {blockHits, blockFallbacks, biomeHits, biomeFallbacks, shadowChecks, shadowMismatches}. */
    public static long[] counters() {
        return new long[] {
            blockHits.sum(), blockFallbacks.sum(),
            biomeHits.sum(), biomeFallbacks.sum(),
            shadowChecks.sum(), shadowMismatches.sum()
        };
    }

    private static <T extends Comparable<T>> BlockState applyProperty(BlockState state, Property<T> prop, String valueStr) {
        Optional<T> parsed = prop.getValue(valueStr);
        if (parsed.isEmpty()) return null;
        return state.setValue(prop, parsed.get());
    }

    private static BlockState decodeBlockEntry(Tag entry) {
        String idStr;
        CompoundTag props = null;
        if (entry instanceof StringTag st) {
            idStr = st.value();
        } else if (entry instanceof CompoundTag ct) {
            if (!(ct.get("id") instanceof StringTag idTag)) return null;
            idStr = idTag.value();
            if (ct.size() == 2) {
                if (!(ct.get("properties") instanceof CompoundTag pTag)) return null;
                props = pTag;
            } else if (ct.size() != 1) {
                return null;
            }
        } else {
            return null;
        }
        Identifier id = Identifier.tryParse(idStr);
        if (id == null) return null;
        Optional<Holder.Reference<Block>> ref = BuiltInRegistries.BLOCK.get(id);
        if (ref.isEmpty()) return null;
        Block block = ref.get().value();
        BlockState state = block.defaultBlockState();
        if (props != null && !props.isEmpty()) {
            StateDefinition<Block, BlockState> def = block.getStateDefinition();
            for (var e : props.entrySet()) {
                Property<?> prop = def.getProperty(e.getKey());
                if (prop == null || !(e.getValue() instanceof StringTag valTag)) return null;
                state = applyProperty(state, prop, valTag.value());
                if (state == null) return null;
            }
        }
        return state;
    }

    private static boolean canonicalContainer(CompoundTag tag) {
        int size = tag.size();
        if (size == 1) return tag.get("palette") instanceof ListTag list && !list.isEmpty();
        if (size == 2) return tag.get("palette") instanceof ListTag list && !list.isEmpty() && tag.contains("data");
        return false;
    }

    public static PalettedContainer<BlockState> tryDecodeBlocks(
        CompoundTag tag,
        Strategy<BlockState> strategy,
        BlockState defaultValue
    ) {
        if (!SHADOW_OK.get() || !canonicalContainer(tag)) {
            if (TRACK) blockFallbacks.increment();
            return null;
        }
        ListTag palTag = (ListTag) tag.get("palette");
        int palSize = palTag.size();
        Configuration cfg = PalettedContainer.armora$configForPaletteSize(strategy, palSize);
        if (cfg.alwaysRepack() || cfg.bitsInMemory() != cfg.bitsInStorage()) {
            if (TRACK) blockFallbacks.increment();
            return null;
        }
        List<BlockState> entries = new ArrayList<>(palSize);
        for (int i = 0; i < palSize; i++) {
            BlockState state = decodeBlockEntry(palTag.get(i));
            if (state == null) {
                if (TRACK) blockFallbacks.increment();
                return null;
            }
            entries.add(state);
        }
        int entryCount = strategy.entryCount();
        int bits = cfg.bitsInMemory();
        BitStorage storage;
        if (bits == 0) {
            if (tag.contains("data")) {
                if (TRACK) blockFallbacks.increment();
                return null;
            }
            storage = new ZeroBitStorage(entryCount);
        } else {
            if (!(tag.get("data") instanceof LongArrayTag lat)) {
                if (TRACK) blockFallbacks.increment();
                return null;
            }
            long[] src = lat.getAsLongArray();
            int perLong = 64 / bits;
            int expectedLen = (entryCount + perLong - 1) / perLong;
            if (src.length != expectedLen) {
                if (TRACK) blockFallbacks.increment();
                return null;
            }
            // Clone to preserve mutation isolation from the backing NBT LongArrayTag.
            storage = new SimpleBitStorage(bits, entryCount, src.clone());
        }
        Palette<BlockState> palette = cfg.createPalette(strategy, entries);
        if (TRACK) blockHits.increment();
        return PalettedContainer.armora$createDirect(strategy, cfg, storage, palette, entries, defaultValue);
    }

    public static PalettedContainer<Holder<Biome>> tryDecodeBiomes(
        CompoundTag tag,
        Strategy<Holder<Biome>> strategy,
        Registry<Biome> biomeRegistry,
        Holder<Biome> defaultValue
    ) {
        if (!SHADOW_OK.get() || !canonicalContainer(tag)) {
            if (TRACK) biomeFallbacks.increment();
            return null;
        }
        ListTag palTag = (ListTag) tag.get("palette");
        int palSize = palTag.size();
        Configuration cfg = PalettedContainer.armora$configForPaletteSize(strategy, palSize);
        if (cfg.alwaysRepack() || cfg.bitsInMemory() != cfg.bitsInStorage()) {
            if (TRACK) biomeFallbacks.increment();
            return null;
        }
        List<Holder<Biome>> entries = new ArrayList<>(palSize);
        for (int i = 0; i < palSize; i++) {
            if (!(palTag.get(i) instanceof StringTag st)) {
                if (TRACK) biomeFallbacks.increment();
                return null;
            }
            Identifier id = Identifier.tryParse(st.value());
            if (id == null) {
                if (TRACK) biomeFallbacks.increment();
                return null;
            }
            Optional<Holder.Reference<Biome>> ref = biomeRegistry.get(id);
            if (ref.isEmpty()) {
                if (TRACK) biomeFallbacks.increment();
                return null;
            }
            entries.add(ref.get());
        }
        int entryCount = strategy.entryCount();
        int bits = cfg.bitsInMemory();
        BitStorage storage;
        if (bits == 0) {
            if (tag.contains("data")) {
                if (TRACK) biomeFallbacks.increment();
                return null;
            }
            storage = new ZeroBitStorage(entryCount);
        } else {
            if (!(tag.get("data") instanceof LongArrayTag lat)) {
                if (TRACK) biomeFallbacks.increment();
                return null;
            }
            long[] src = lat.getAsLongArray();
            int perLong = 64 / bits;
            int expectedLen = (entryCount + perLong - 1) / perLong;
            if (src.length != expectedLen) {
                if (TRACK) biomeFallbacks.increment();
                return null;
            }
            storage = new SimpleBitStorage(bits, entryCount, src.clone());
        }
        Palette<Holder<Biome>> palette = cfg.createPalette(strategy, entries);
        if (TRACK) biomeHits.increment();
        return PalettedContainer.armora$createDirect(strategy, cfg, storage, palette, entries, defaultValue);
    }

    public static <T> void verifyShadow(PalettedContainer<T> direct, PalettedContainer<T> dfu, String kind) {
        if (!SHADOW_OK.get()) return;
        shadowChecks.increment();
        var dData = direct.data;
        var fData = dfu.data;
        if (dData.storage().getBits() != fData.storage().getBits()
            || dData.palette().getSize() != fData.palette().getSize()
            || dData.storage().getSize() != fData.storage().getSize()) {
            mismatch("metadata mismatch on " + kind);
            return;
        }
        int palSize = dData.palette().getSize();
        for (int i = 0; i < palSize; i++) {
            if (!Objects.equals(dData.palette().valueFor(i), fData.palette().valueFor(i))) {
                mismatch("palette mismatch on " + kind + " at id=" + i);
                return;
            }
        }
        int size = dData.storage().getSize();
        for (int v = 0; v < size; v++) {
            if (!Objects.equals(direct.get(v), dfu.get(v))) {
                mismatch("voxel mismatch on " + kind + " at index=" + v);
                return;
            }
        }
    }

    private static void mismatch(String reason) {
        shadowMismatches.increment();
        if (SHADOW_OK.getAndSet(false)) {
            LOG.severe("ArmoraMC directSectionDecode disabled for this run: " + reason);
        }
    }
}
