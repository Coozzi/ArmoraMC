package net.minecraft.world.level.levelgen.material;

import com.mojang.datafixers.util.Pair;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.material.condition.BiomeCondition;
import net.minecraft.world.level.levelgen.material.condition.NoiseThresholdCondition;
import net.minecraft.world.level.levelgen.material.condition.YCondition;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import net.minecraft.world.level.levelgen.structure.templatesystem.AlwaysTrueTest;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import sun.misc.Unsafe;

/**
 * Checks parts of the patches 0065 and 0068 that ordinary terrain does not reach:
 * 1. If the biomes of a chunk are not known, every rule still asks for its biome, because the answer can depend on earlier questions.
 * 2. A rule for a biome that is not in the chunk still fails at once if its noise does not exist.
 * 3. Such a rule is left out if the biomes are known.
 * 4. An ore vein that starts within another one gets its own memory, and the shared memory is free again after an error.
 */
public final class SurfaceRuleChecks {
    private static Unsafe unsafe() throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (Unsafe) f.get(null);
    }

    private static void setField(final Class<?> cls, final Object target, final String name, final Object value) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void assertTrue(final boolean cond, final String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static WorldGenerationContext worldGenContext() throws Exception {
        WorldGenerationContext wgc = (WorldGenerationContext) unsafe().allocateInstance(WorldGenerationContext.class);
        setField(WorldGenerationContext.class, wgc, "minY", -64);
        setField(WorldGenerationContext.class, wgc, "height", 384);
        setField(WorldGenerationContext.class, wgc, "seaLevel", 63);
        return wgc;
    }

    private static Holder<Biome> freshBiome() throws Exception {
        return Holder.direct((Biome) unsafe().allocateInstance(Biome.class));
    }

    private static void checkBiomeTieBreakPreserved() throws Exception {
        Holder<Biome> biomeA = freshBiome();
        Holder<Biome> biomeB = freshBiome();
        assertTrue(!biomeA.equals(biomeB), "biomes must be distinct");
        @SuppressWarnings("unchecked")
        Holder<Biome>[] cached = new Holder[]{biomeA};
        int[] calls = {0};
        Function<BlockPos, Holder<Biome>> biomeGetter = pos -> {
            calls[0]++;
            if (pos.getY() == 66) {
                cached[0] = biomeB;
                return biomeB;
            }
            return cached[0];
        };
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState gold = Blocks.GOLD_BLOCK.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();
        MaterialRule rule = new SequenceRule(List.of(
            new ConditionRule(new BiomeCondition(HolderSet.direct(biomeB)), new SequenceRule(List.of())),
            new ConditionRule(new YCondition(VerticalAnchor.absolute(66), 0, false), new BlockRule(grass)),
            new ConditionRule(new BiomeCondition(HolderSet.direct(biomeB)), new BlockRule(gold)),
            new BlockRule(dirt)
        ));
        DensityVolume volume = new DensityVolume(1, 1, 1, 0, 66, 0);
        WorldGenerationContext wgc = worldGenContext();
        MaterialRuleContext ctx = new MaterialRuleContext(null, null, volume, null, biomeGetter, wgc, null);
        RuleEvaluator compiled = rule.compile(ctx);

        setField(MaterialRuleContext.class, ctx, "lastUpdateXZ", 1L);
        setField(MaterialRuleContext.class, ctx, "blockX", 0);
        setField(MaterialRuleContext.class, ctx, "blockZ", 0);
        setField(MaterialRuleContext.class, ctx, "surfaceDepth", 0);
        ctx.updateY(1, 1, Integer.MIN_VALUE, 66);
        BlockState at66 = compiled.tryApply(0, 66, 0);
        assertTrue(at66 == grass, "expected grass at Y=66, got " + at66);
        assertTrue(calls[0] == 1, "expected biome condition with empty sequence to still query biome at Y=66, calls=" + calls[0]);

        ctx.updateY(1, 1, Integer.MIN_VALUE, 65);
        BlockState at65 = compiled.tryApply(0, 65, 0);
        assertTrue(at65 == gold, "expected gold at Y=65 (cached biome B), got " + at65);
    }

    private static void checkImpossibleBiomeStillCompilesChild() throws Exception {
        Holder<Biome> biomeA = freshBiome();
        Holder<Biome> biomeB = freshBiome();
        ResourceKey<NormalNoise> missing = ResourceKey.create(Registries.NOISE, Identifier.withDefaultNamespace("nonexistent_armora_test"));
        RandomState rs = (RandomState) unsafe().allocateInstance(RandomState.class);
        setField(RandomState.class, rs, "noiseInstances", new ConcurrentHashMap<>());
        setField(RandomState.class, rs, "random", new LegacyRandomSource(0L).forkPositional());
        setField(RandomState.class, rs, "noises", new HolderGetter<NormalNoise>() {
            @Override
            public Optional<Holder.Reference<NormalNoise>> get(final ResourceKey<NormalNoise> resourceKey) {
                return Optional.empty();
            }

            @Override
            public Optional<HolderSet.Named<NormalNoise>> get(final TagKey<NormalNoise> tagKey) {
                return Optional.empty();
            }
        });
        DensityVolume volume = new DensityVolume(16, 16, 16, 0, 0, 0);
        WorldGenerationContext wgc = worldGenContext();
        MaterialRuleContext ctx = new MaterialRuleContext(null, rs, volume, null, pos -> biomeA, wgc, Set.of(biomeA));

        MaterialRule badRule = new ConditionRule(
            new BiomeCondition(HolderSet.direct(biomeB)),
            new ConditionRule(new NoiseThresholdCondition(missing, 0.0, 1.0, false), new BlockRule(Blocks.STONE.defaultBlockState()))
        );
        boolean threw = false;
        try {
            badRule.compile(ctx);
        } catch (final NoSuchElementException | IllegalStateException expected) {
            threw = true;
            assertTrue(String.valueOf(expected.getMessage()).contains("nonexistent_armora_test"),
                "unexpected missing-noise exception: " + expected);
        }
        assertTrue(threw, "expected compile() to throw for missing noise under impossible biome");
    }

    private static void checkImpossibleBiomeStillOptimizes() throws Exception {
        Holder<Biome> biomeA = freshBiome();
        Holder<Biome> biomeB = freshBiome();
        DensityVolume volume = new DensityVolume(16, 16, 16, 0, 0, 0);
        WorldGenerationContext wgc = worldGenContext();
        MaterialRuleContext ctx = new MaterialRuleContext(null, null, volume, null, pos -> biomeA, wgc, Set.of(biomeA));

        RuleEvaluator r1 = new ConditionRule(
            new BiomeCondition(HolderSet.direct(biomeB)),
            new BlockRule(Blocks.GOLD_BLOCK.defaultBlockState())
        ).compile(ctx);
        assertTrue(r1 == RuleEvaluator.NOTHING, "expected impossible biome rule to compile to NOTHING");

        RuleEvaluator r2 = new ConditionRule(
            new YCondition(VerticalAnchor.absolute(60), 0, false),
            new ConditionRule(new BiomeCondition(HolderSet.direct(biomeB)), new BlockRule(Blocks.GOLD_BLOCK.defaultBlockState()))
        ).compile(ctx);
        assertTrue(r2 == RuleEvaluator.NOTHING, "expected settled condition over NOTHING with possibleBiomes!=null to collapse to NOTHING");
    }

    private static void checkOreFeatureReentrancyGuard() throws Exception {
        Field scratchField = OreFeature.class.getDeclaredField("SCRATCH");
        scratchField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ThreadLocal<Object> tl = (ThreadLocal<Object>) scratchField.get(null);
        Object scratch = tl.get();
        Class<?> scratchClass = scratch.getClass();
        Field testedField = scratchClass.getDeclaredField("tested");
        Field dataField = scratchClass.getDeclaredField("data");
        Field inUseField = scratchClass.getDeclaredField("inUse");
        testedField.setAccessible(true);
        dataField.setAccessible(true);
        inUseField.setAccessible(true);

        BitSet tested = (BitSet) testedField.get(scratch);
        double[] data = (double[]) dataField.get(scratch);
        assertTrue(!inUseField.getBoolean(scratch), "expected scratch.inUse to start false");

        OreFeature ore = new OreFeature(AlwaysTrueTest.INSTANCE, Blocks.STONE.defaultBlockState(), 8);
        Method doPlace = OreFeature.class.getDeclaredMethod(
            "doPlace",
            WorldGenLevel.class, net.minecraft.util.RandomSource.class,
            double.class, double.class, double.class, double.class, double.class, double.class,
            int.class, int.class, int.class, int.class, int.class
        );
        doPlace.setAccessible(true);
        WorldGenRegion region = (WorldGenRegion) unsafe().allocateInstance(WorldGenRegion.class);

        // The random numbers of the outer vein start a second vein in between, which must leave the memory of the first alone.
        inUseField.setBoolean(scratch, false);
        tested.clear();
        tested.set(42);
        data[0] = 1234.5;
        boolean[] nestedRan = {false};
        boolean[] sawInUseDuringNested = {false};
        double[] outerFirstAfterNested = {Double.NaN};
        net.minecraft.util.RandomSource reentrantRandom = new LegacyRandomSource(1L) {
            private int draws;

            @Override
            public double nextDouble() {
                double val = super.nextDouble();
                if (++this.draws == 2) {
                    nestedRan[0] = true;
                    try {
                        sawInUseDuringNested[0] = inUseField.getBoolean(scratch);
                        double outerData0 = data[0];
                        tested.set(7);
                        try {
                            doPlace.invoke(ore, region, new LegacyRandomSource(99L), 50.5, 50.5, 50.5, 50.5, 51.5, 51.5, 48, 50, 48, 4, 4);
                            throw new AssertionError("expected NullPointerException from nested stub WorldGenRegion");
                        } catch (final InvocationTargetException ex) {
                            assertTrue(ex.getCause() instanceof NullPointerException, "expected nested NPE cause, got " + ex.getCause());
                        }
                        assertTrue(inUseField.getBoolean(scratch), "nested reentrant call cleared outer scratch.inUse");
                        assertTrue(tested.get(7), "nested reentrant call cleared outer scratch.tested");
                        assertTrue(data[0] == outerData0, "nested reentrant call overwrote outer scratch.data[0]");
                        outerFirstAfterNested[0] = data[0];
                    } catch (final Exception e) {
                        throw new RuntimeException(e);
                    }
                }
                return val;
            }
        };
        try {
            doPlace.invoke(ore, region, reentrantRandom, 1.5, 1.5, 1.5, 1.5, 11.5, 11.5, 0, 10, 0, 4, 4);
            throw new AssertionError("expected NullPointerException from outer stub WorldGenRegion");
        } catch (final InvocationTargetException ex) {
            assertTrue(ex.getCause() instanceof NullPointerException, "expected outer NPE cause, got " + ex.getCause());
        }
        assertTrue(nestedRan[0], "nested reentrant invocation never ran");
        assertTrue(sawInUseDuringNested[0], "outer call did not set scratch.inUse = true before calling RandomSource");
        assertTrue(!inUseField.getBoolean(scratch), "outer call did not reset scratch.inUse = false in finally after throw");
        assertTrue(!tested.get(42), "outer owner call did not clear stale scratch.tested");
        assertTrue(outerFirstAfterNested[0] == 1.5, "unexpected outer data[0]=" + outerFirstAfterNested[0]);
    }

    public static void main(final String[] args) throws Exception {
        java.io.PrintStream out = System.out;
        try {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            checkBiomeTieBreakPreserved();
            out.println("ok biome tie-break preservation");
            checkImpossibleBiomeStillCompilesChild();
            out.println("ok compile-time missing noise error preserved");
            checkImpossibleBiomeStillOptimizes();
            out.println("ok impossible biome optimization active");
            checkOreFeatureReentrancyGuard();
            out.println("ok OreFeature reentrancy guard");
            out.println("PASS SurfaceRuleChecks");
        } catch (final Throwable t) {
            t.printStackTrace(out);
            System.exit(1);
        }
    }
}
