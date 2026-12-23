package net.minecraft.world.entity;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;

/** Drives the collector of block effects and a copy of the upstream one with the same random calls. Both must keep the same effects in the same order. */
public final class BlockEffectChecks {
    /** The upstream algorithm: every step looks at every kind of effect. */
    static final class Upstream {
        final Map<InsideBlockEffectType, Consumer<Entity>> effects = new EnumMap<>(InsideBlockEffectType.class);
        final Map<InsideBlockEffectType, List<Consumer<Entity>>> before = new EnumMap<>(InsideBlockEffectType.class);
        final Map<InsideBlockEffectType, List<Consumer<Entity>>> after = new EnumMap<>(InsideBlockEffectType.class);
        final List<Consumer<Entity>> done = new ArrayList<>();
        BlockPos pos;
        int last = -1;

        void advance(int step, BlockPos at) {
            pos = at;
            if (last != step) {
                last = step;
                flush();
            }
        }

        void flush() {
            for (var type : InsideBlockEffectType.values()) {
                done.addAll(before.getOrDefault(type, List.of()));
                if (effects.containsKey(type)) done.add(effects.get(type));
                done.addAll(after.getOrDefault(type, List.of()));
            }
            effects.clear();
            before.clear();
            after.clear();
        }
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    /** Through applyAndClear: an effect that fails leaves the effects of its step behind, as upstream does, and the next step still counts. */
    private static void throwing() throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        var entity = (Entity) ((sun.misc.Unsafe) unsafe.get(null)).allocateInstance(Marker.class);  // alive, and never in a world
        var ran = new ArrayList<String>();
        var collector = new InsideBlockEffectApplier.StepBasedCollector();
        collector.advanceStep(0, BlockPos.ZERO);
        collector.runBefore(InsideBlockEffectType.FREEZE, e -> ran.add("one"));
        collector.advanceStep(1, BlockPos.ZERO);
        collector.runAfter(InsideBlockEffectType.EXTINGUISH, e -> {
            ran.add("two");
            if (ran.size() == 2) throw new IllegalStateException("expected");
        });
        try {
            collector.applyAndClear(entity);
            throw new AssertionError("no failure");
        } catch (IllegalStateException expected) {
            // The entity ticks again after this.
        }
        collector.advanceStep(2, BlockPos.ZERO);
        collector.runBefore(InsideBlockEffectType.FREEZE, e -> ran.add("three"));
        collector.applyAndClear(entity);
        collector.applyAndClear(entity);
        if (!ran.equals(List.of("one", "two", "one", "two", "three"))) throw new AssertionError("after a failure: " + ran);
    }

    public static void main(String[] args) throws Exception {
        var out = System.out;  // the server replaces it
        var types = InsideBlockEffectType.values();
        var random = new Random(26);
        var flush = InsideBlockEffectApplier.StepBasedCollector.class.getDeclaredMethod("flushStep");
        flush.setAccessible(true);
        var last = InsideBlockEffectApplier.StepBasedCollector.class.getDeclaredField("lastStep");
        last.setAccessible(true);
        var actual = new InsideBlockEffectApplier.StepBasedCollector();  // one entity keeps one collector for its whole life
        int effects = 0, idle = 0;
        for (int round = 0; round < 200_000; round++) {
            var expected = new Upstream();
            int step = 0;
            for (int block = random.nextInt(6); block > 0; block--) {
                step += random.nextInt(3) / 2;
                var pos = new BlockPos(random.nextInt(9), random.nextInt(9), random.nextInt(9));
                expected.advance(step, pos);
                actual.advanceStep(step, pos);
                // Most blocks do nothing. Some record several effects, also twice the same kind.
                for (int call = random.nextInt(3) == 0 ? random.nextInt(5) : 0; call > 0; call--) {
                    var type = types[random.nextInt(types.length)];
                    Consumer<Entity> own = entity -> {};
                    switch (random.nextInt(3)) {
                        case 0 -> {
                            expected.effects.put(type, new InsideBlockEffectApplier.StepBasedCollector.RecordedEffect(pos, type.effect()));
                            actual.apply(type);
                        }
                        case 1 -> {
                            expected.before.computeIfAbsent(type, key -> new ArrayList<>()).add(own);
                            actual.runBefore(type, own);
                        }
                        default -> {
                            expected.after.computeIfAbsent(type, key -> new ArrayList<>()).add(own);
                            actual.runAfter(type, own);
                        }
                    }
                }
            }
            expected.flush();
            flush.invoke(actual);
            var kept = (List<?>) field(actual, "finalEffects");
            if (!kept.equals(expected.done)) throw new AssertionError("round " + round + ": " + kept + " instead of " + expected.done);
            effects += kept.size();
            if (kept.isEmpty()) idle++;
            kept.clear();  // what applyAndClear does after the effects ran
            last.setInt(actual, -1);
        }
        throwing();
        if (effects < 100_000 || idle < 50_000) throw new AssertionError("too few cases: " + effects + " effects, " + idle + " empty rounds");
        out.println("PASS block effects: " + effects + " effects in the same order, " + idle + " rounds without any");
    }
}
