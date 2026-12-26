package net.minecraft.world.level.levelgen;

import java.util.SplittableRandom;
import java.util.stream.IntStream;
import net.minecraft.util.Mth;

/**
 * Compares the first float and double of a position, calculated without a random source, with those of the original source.
 * Usage: FirstNumberChecks POSITIONS SEED
 */
public final class FirstNumberChecks {
    public static void main(final String[] args) {
        final int parts = 100, each = Integer.parseInt(args[0]) / parts;
        final long seed = Long.parseLong(args[1]);
        final long different = IntStream.range(0, parts).parallel().mapToLong(part -> part(new SplittableRandom(seed + part), each)).sum();
        // The one seed that the generator replaces, because it would only return zeros.
        final int x = 12, y = -34, z = 56;
        final var zero = new XoroshiroRandomSource.XoroshiroPositionalRandomFactory(Mth.getSeed(x, y, z), 0L);
        final boolean special = same(zero, x, y, z) && zero.at(x, y, z).nextLong() != 0L;
        final var legacy = new LegacyRandomSource(seed).forkPositional();
        final boolean others = same(legacy, x, y, z);
        System.out.println(parts * (long) each + " positions, " + different + " different; zero seed " + special + ", other source " + others);
        if (different != 0 || !special || !others || each == 0) throw new AssertionError("FAIL");
        System.out.println("PASS FirstNumberChecks");
    }

    private static long part(final SplittableRandom random, final int count) {
        long different = 0;
        PositionalRandomFactory source = null;
        for (int i = 0; i < count; i++) {
            if ((i & 1023) == 0) source = new XoroshiroRandomSource(random.nextLong(), random.nextLong()).forkPositional();
            if (!same(source, random.nextInt(-30_000_000, 30_000_000), random.nextInt(-2032, 2032), random.nextInt(-30_000_000, 30_000_000))) different++;
        }
        return different;
    }

    private static boolean same(final PositionalRandomFactory source, final int x, final int y, final int z) {
        return Float.floatToRawIntBits(source.at(x, y, z).nextFloat()) == Float.floatToRawIntBits(source.firstFloat(x, y, z))
            && Double.doubleToRawLongBits(source.at(x, y, z).nextDouble()) == Double.doubleToRawLongBits(source.firstDouble(x, y, z));
    }
}
