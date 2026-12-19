package org.mcserver.acceleration;

import ca.spottedleaf.moonrise.patches.nbt_rw.FastNBTParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.TreeSet;
import java.util.zip.InflaterInputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.FastBufferedInputStream;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** Differential and edge-case checks for DirectSectionDecode against DFU codecs. */
public final class DirectSectionDecodeChecks {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static byte[] inflateBytes(byte[] comp) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, comp.length * 8));
        byte[] buf = new byte[8192];
        try (var in = new FastBufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(comp)))) {
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Biome dummyBiome() {
        return new Biome.BiomeBuilder()
            .temperature(0.5f)
            .downfall(0.5f)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).build())
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
    }

    private static <T> void assertSameContainer(String label, PalettedContainer<T> a, PalettedContainer<T> b) {
        check(a != null && b != null, label + ": unexpected null");
        var ad = a.data;
        var bd = b.data;
        check(ad.storage().getBits() == bd.storage().getBits(),
            label + ": bits " + ad.storage().getBits() + " != " + bd.storage().getBits());
        check(ad.palette().getSize() == bd.palette().getSize(),
            label + ": palette size " + ad.palette().getSize() + " != " + bd.palette().getSize());
        int palSize = ad.palette().getSize();
        for (int i = 0; i < palSize; i++) {
            check(Objects.equals(ad.palette().valueFor(i), bd.palette().valueFor(i)),
                label + ": palette[" + i + "] mismatch");
        }
        int entryCount = ad.storage().getSize();
        check(entryCount == bd.storage().getSize(), label + ": size mismatch");
        for (int v = 0; v < entryCount; v++) {
            check(Objects.equals(a.get(v), b.get(v)), label + ": voxel[" + v + "] mismatch");
        }
    }

    private static CompoundTag sectionTag(ListTag palette, Tag data) {
        CompoundTag ct = new CompoundTag();
        ct.put("palette", palette);
        if (data != null) ct.put("data", data);
        return ct;
    }

    private static long[] packWords(int bits, int entryCount, int palSize) {
        int[] values = new int[entryCount];
        for (int i = 0; i < entryCount; i++) values[i] = i % palSize;
        return new SimpleBitStorage(bits, entryCount, values).getRaw();
    }

    private static final java.io.PrintStream REAL_OUT = System.out;

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        Strategy<BlockState> blockStrategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        BlockState air = Blocks.AIR.defaultBlockState();
        Codec<PalettedContainer<BlockState>> blockCodec = PalettedContainer.codecRW(BlockState.CODEC, blockStrategy, air, null);

        // Pre-read MCA chunks if supplied so we register every biome name cleanly before freezing.
        TreeSet<String> biomeNames = new TreeSet<>();
        biomeNames.add("minecraft:plains");
        CompoundTag[] chunkRoots = new CompoundTag[0];
        if (args.length >= 1) {
            byte[] file = Files.readAllBytes(Path.of(args[0]));
            java.util.List<CompoundTag> roots = new java.util.ArrayList<>(1024);
            for (int i = 0; i < 1024; i++) {
                int off = ((file[i * 4] & 0xFF) << 16) | ((file[i * 4 + 1] & 0xFF) << 8) | (file[i * 4 + 2] & 0xFF);
                if (off == 0) continue;
                int pos = off * 4096;
                int len = ByteBuffer.wrap(file, pos, 4).getInt();
                byte[] comp = Arrays.copyOfRange(file, pos + 5, pos + 4 + len);
                CompoundTag root = FastNBTParser.nbtIoReadStream(new ByteArrayInputStream(inflateBytes(comp)), NbtAccounter.unlimitedHeap());
                roots.add(root);
                ListTag sections = root.getListOrEmpty("sections");
                for (int j = 0; j < sections.size(); j++) {
                    CompoundTag sec = sections.getCompound(j).orElse(null);
                    if (sec == null) continue;
                    CompoundTag bi = sec.getCompound("biomes").orElse(null);
                    if (bi == null) continue;
                    ListTag pal = bi.getListOrEmpty("palette");
                    for (int k = 0; k < pal.size(); k++) {
                        if (pal.get(k) instanceof StringTag st) biomeNames.add(st.value());
                    }
                }
            }
            chunkRoots = roots.toArray(new CompoundTag[0]);
        }

        MappedRegistry<Biome> biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        for (String name : biomeNames) {
            ResourceKey<Biome> key = ResourceKey.create(Registries.BIOME, Identifier.parse(name));
            biomeRegistry.register(key, dummyBiome(), RegistrationInfo.BUILT_IN);
        }
        biomeRegistry.freeze();
        Strategy<Holder<Biome>> biomeStrategy = Strategy.createForBiomes(biomeRegistry.asHolderIdMap());
        Holder<Biome> defaultBiome = biomeRegistry.getOrThrow(Biomes.PLAINS);
        Codec<PalettedContainer<Holder<Biome>>> biomeCodec = PalettedContainer.codecRW(
            biomeRegistry.holderByNameCodec(), biomeStrategy, defaultBiome, null);

        // (a) Full MCA differential verification
        int blockSections = 0;
        int biomeSections = 0;
        for (CompoundTag root : chunkRoots) {
            ListTag sections = root.getListOrEmpty("sections");
            for (int j = 0; j < sections.size(); j++) {
                CompoundTag sec = sections.getCompound(j).orElse(null);
                if (sec == null) continue;
                CompoundTag bs = sec.getCompound("block_states").orElse(null);
                if (bs != null) {
                    var dfu = blockCodec.parse(NbtOps.INSTANCE, bs).getOrThrow();
                    var direct = DirectSectionDecode.tryDecodeBlocks(bs, blockStrategy, air);
                    assertSameContainer("mca block_states " + blockSections, direct, dfu);
                    blockSections++;
                }
                CompoundTag bi = sec.getCompound("biomes").orElse(null);
                if (bi != null) {
                    var dfu = biomeCodec.parse(NbtOps.INSTANCE, bi).getOrThrow();
                    var direct = DirectSectionDecode.tryDecodeBiomes(bi, biomeStrategy, biomeRegistry, defaultBiome);
                    assertSameContainer("mca biomes " + biomeSections, direct, dfu);
                    biomeSections++;
                }
            }
        }

        // (b) Synthetic canonical shapes
        int syntheticChecks = 0;
        // Singleton string
        {
            ListTag pal = new ListTag(); pal.add(StringTag.valueOf("minecraft:stone"));
            CompoundTag tag = sectionTag(pal, null);
            assertSameContainer("singleton str", DirectSectionDecode.tryDecodeBlocks(tag, blockStrategy, air),
                blockCodec.parse(NbtOps.INSTANCE, tag).getOrThrow());
            syntheticChecks++;
        }
        // Singleton {"id": str}
        {
            CompoundTag entry = new CompoundTag(); entry.putString("id", "minecraft:granite");
            ListTag pal = new ListTag(); pal.add(entry);
            CompoundTag tag = sectionTag(pal, null);
            assertSameContainer("singleton id", DirectSectionDecode.tryDecodeBlocks(tag, blockStrategy, air),
                blockCodec.parse(NbtOps.INSTANCE, tag).getOrThrow());
            syntheticChecks++;
        }
        // 4-bit mixed with StringTag, {"id": str}, {"id": str, "properties": {...}}, and duplicate entry
        {
            CompoundTag grassSnowy = new CompoundTag();
            grassSnowy.putString("id", "minecraft:grass_block");
            CompoundTag gProps = new CompoundTag(); gProps.putString("snowy", "true");
            grassSnowy.put("properties", gProps);
            CompoundTag oakLog = new CompoundTag();
            oakLog.putString("id", "minecraft:oak_log");
            CompoundTag lProps = new CompoundTag(); lProps.putString("axis", "x");
            oakLog.put("properties", lProps);
            CompoundTag stoneObj = new CompoundTag(); stoneObj.putString("id", "minecraft:stone");
            ListTag pal = new ListTag();
            pal.add(StringTag.valueOf("minecraft:air"));
            pal.add(stoneObj);
            pal.add(grassSnowy);
            pal.add(oakLog);
            pal.add(StringTag.valueOf("minecraft:air")); // duplicate
            CompoundTag tag = sectionTag(pal, new LongArrayTag(packWords(4, 4096, pal.size())));
            assertSameContainer("mixed 4bit canonical", DirectSectionDecode.tryDecodeBlocks(tag, blockStrategy, air),
                blockCodec.parse(NbtOps.INSTANCE, tag).getOrThrow());
            syntheticChecks++;
        }
        // 5-bit and 6-bit
        for (int[] spec : new int[][]{{5, 18}, {6, 35}}) {
            ListTag pal = new ListTag();
            int idx = 0;
            for (var ref : BuiltInRegistries.BLOCK.listElements().toList()) {
                if (idx >= spec[1]) break;
                pal.add(StringTag.valueOf(ref.key().identifier().toString()));
                idx++;
            }
            CompoundTag tag = sectionTag(pal, new LongArrayTag(packWords(spec[0], 4096, pal.size())));
            assertSameContainer("mixed " + spec[0] + "bit", DirectSectionDecode.tryDecodeBlocks(tag, blockStrategy, air),
                blockCodec.parse(NbtOps.INSTANCE, tag).getOrThrow());
            syntheticChecks++;
        }

        // (c) Fallback-to-null cases
        int fallbackChecks = 0;
        // Unknown block ID (must NOT decode to AIR via DefaultedMappedRegistry!)
        {
            ListTag pal = new ListTag(); pal.add(StringTag.valueOf("minecraft:nonexistent_block_xyz"));
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "unknown block");
            fallbackChecks++;
        }
        // Unknown biome ID
        {
            ListTag pal = new ListTag(); pal.add(StringTag.valueOf("minecraft:nonexistent_biome_xyz"));
            check(DirectSectionDecode.tryDecodeBiomes(sectionTag(pal, null), biomeStrategy, biomeRegistry, defaultBiome) == null, "unknown biome");
            fallbackChecks++;
        }
        // Unknown property name
        {
            CompoundTag e = new CompoundTag(); e.putString("id", "minecraft:grass_block");
            CompoundTag p = new CompoundTag(); p.putString("no_such_prop", "true"); e.put("properties", p);
            ListTag pal = new ListTag(); pal.add(e);
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "unknown prop");
            fallbackChecks++;
        }
        // Invalid property value
        {
            CompoundTag e = new CompoundTag(); e.putString("id", "minecraft:grass_block");
            CompoundTag p = new CompoundTag(); p.putString("snowy", "maybe"); e.put("properties", p);
            ListTag pal = new ListTag(); pal.add(e);
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "bad prop value");
            fallbackChecks++;
        }
        // Non-string property value
        {
            CompoundTag e = new CompoundTag(); e.putString("id", "minecraft:grass_block");
            CompoundTag p = new CompoundTag(); p.put("snowy", IntTag.valueOf(1)); e.put("properties", p);
            ListTag pal = new ListTag(); pal.add(e);
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "int prop value");
            fallbackChecks++;
        }
        // Extra field in container
        {
            ListTag pal = new ListTag(); pal.add(StringTag.valueOf("minecraft:stone"));
            CompoundTag tag = sectionTag(pal, null); tag.putInt("extra", 1);
            check(DirectSectionDecode.tryDecodeBlocks(tag, blockStrategy, air) == null, "extra container field");
            fallbackChecks++;
        }
        // Extra field in block state compound
        {
            CompoundTag e = new CompoundTag(); e.putString("id", "minecraft:stone"); e.putInt("extra", 1);
            ListTag pal = new ListTag(); pal.add(e);
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "extra state field");
            fallbackChecks++;
        }
        // {"": "minecraft:stone"} compound
        {
            CompoundTag e = new CompoundTag(); e.putString("", "minecraft:stone");
            ListTag pal = new ListTag(); pal.add(e);
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "empty-key wrapper");
            fallbackChecks++;
        }
        // Missing data for non-zero palette
        {
            ListTag pal = new ListTag();
            pal.add(StringTag.valueOf("minecraft:air"));
            pal.add(StringTag.valueOf("minecraft:stone"));
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "missing data");
            fallbackChecks++;
        }
        // Wrong-typed data
        {
            ListTag pal = new ListTag();
            pal.add(StringTag.valueOf("minecraft:air"));
            pal.add(StringTag.valueOf("minecraft:stone"));
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, new IntArrayTag(new int[256])), blockStrategy, air) == null, "wrong data type");
            fallbackChecks++;
        }
        // Wrong data length (255 and 257 for 4-bit)
        for (int badLen : new int[]{255, 257}) {
            ListTag pal = new ListTag();
            pal.add(StringTag.valueOf("minecraft:air"));
            pal.add(StringTag.valueOf("minecraft:stone"));
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, new LongArrayTag(new long[badLen])), blockStrategy, air) == null, "bad data len " + badLen);
            fallbackChecks++;
        }
        // Data present on 1-entry (0-bit) palette
        {
            ListTag pal = new ListTag(); pal.add(StringTag.valueOf("minecraft:stone"));
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, new LongArrayTag(new long[1])), blockStrategy, air) == null, "data on 0bit");
            fallbackChecks++;
        }
        // Global palette (>256 distinct block states)
        {
            ListTag pal = new ListTag();
            for (var ref : BuiltInRegistries.BLOCK.listElements().toList()) {
                if (pal.size() >= 260) break;
                pal.add(StringTag.valueOf(ref.key().identifier().toString()));
            }
            check(pal.size() > 256, "need >256 blocks");
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, new LongArrayTag(new long[1])), blockStrategy, air) == null, "global palette");
            fallbackChecks++;
        }

        // (d) Mutation isolation
        {
            ListTag pal = new ListTag();
            pal.add(StringTag.valueOf("minecraft:air"));
            pal.add(StringTag.valueOf("minecraft:stone"));
            LongArrayTag lat = new LongArrayTag(packWords(4, 4096, 2));
            CompoundTag tag = sectionTag(pal, lat);
            var decoded = DirectSectionDecode.tryDecodeBlocks(tag, blockStrategy, air);
            check(decoded != null, "mutation test decode failed");
            BlockState before0 = decoded.get(0);
            lat.getAsLongArray()[0] ^= 1L;
            check(decoded.get(0) == before0, "decoded container aliased NBT LongArrayTag");
            syntheticChecks++;
        }

        // (e) SHADOW mismatch detection and latch (run LAST!)
        {
            var a = new PalettedContainer<>(Blocks.STONE.defaultBlockState(), blockStrategy, null);
            var b = new PalettedContainer<>(Blocks.GRANITE.defaultBlockState(), blockStrategy, null);
            check(DirectSectionDecode.isShadowOk(), "shadow should start ok");
            DirectSectionDecode.verifyShadow(a, b, "test");
            check(!DirectSectionDecode.isShadowOk(), "shadow mismatch must latch false");
            check(DirectSectionDecode.counters()[5] >= 1L, "shadow mismatch counter not incremented");
            ListTag pal = new ListTag(); pal.add(StringTag.valueOf("minecraft:stone"));
            check(DirectSectionDecode.tryDecodeBlocks(sectionTag(pal, null), blockStrategy, air) == null, "must return null after shadow mismatch");
            syntheticChecks++;
        }

        REAL_OUT.println("{\"ok\":true,\"blockSections\":" + blockSections
            + ",\"biomeSections\":" + biomeSections
            + ",\"syntheticChecks\":" + syntheticChecks
            + ",\"fallbackChecks\":" + fallbackChecks + "}");
        REAL_OUT.flush();
    }
}
