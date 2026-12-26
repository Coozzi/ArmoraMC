package org.mcserver.acceleration;

import java.util.Random;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Moves random boxes and checks that the shortcut looks at every block that the original search visits. Many boxes start or end
 * very close to the border of a block, where rounding decides. Run it with the server JAR and its libraries. */
public final class TouchedBlockChecks {
    private static final double[] SIZES = {0.25, 0.5, 0.52, 0.6, 0.7, 0.9, 0.98, 1.0, 1.3, 1.4, 1.8, 1.95, 2.0, 2.7, 4.0};
    private static final double[] CLOSE = {0.0, 1.0E-9, 1.0E-7, 9.0E-6, 1.0E-5, (double) 1.0E-5F, 1.1E-5, 2.0E-5, 0.001};
    private static int outside;

    public static class Base {
        public void act() {
        }
    }

    public static class Missing {
    }

    public static class Quiet extends Base {
        public void other(final Missing missing) {
        }
    }

    public static class Loud extends Quiet {
        @Override
        public void act() {
        }
    }

    /** A plugin may mention classes of another plugin that is not there. Java then cannot tell which methods its classes have. */
    private static void checkMissingTypes() throws Exception {
        final ClassLoader without = new ClassLoader(TouchedBlockChecks.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                if (name.equals(Missing.class.getName())) throw new ClassNotFoundException(name);
                if (!name.equals(Quiet.class.getName())) return super.loadClass(name, resolve);
                final Class<?> loaded = this.findLoadedClass(name);
                if (loaded != null) return loaded;
                try (java.io.InputStream in = this.getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    final byte[] bytes = in.readAllBytes();
                    return this.defineClass(name, bytes, 0, bytes.length);
                } catch (final java.io.IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        };
        expect(false, TouchedBlocks.overrides(Quiet.class, Base.class, "act"), "a class without the method");
        expect(true, TouchedBlocks.overrides(Loud.class, Base.class, "act"), "a class with the method");
        expect(true, TouchedBlocks.overrides(Base.class, Base.class, "gone"), "a method that the base does not have");
        expect(true, TouchedBlocks.overrides(without.loadClass(Quiet.class.getName()), Base.class, "act"), "a class that mentions a missing type");
    }

    private static void expect(final boolean wanted, final boolean found, final String what) {
        if (wanted != found) throw new AssertionError(what + ": " + found);
    }

    private static double near(final Random random, final double value) {
        return switch (random.nextInt(4)) {
            case 0 -> Math.rint(value) + CLOSE[random.nextInt(CLOSE.length)] * (random.nextBoolean() ? 1 : -1);
            case 1 -> Math.rint(value * 16) / 16;
            default -> value;
        };
    }

    private static double step(final Random random) {
        return switch (random.nextInt(5)) {
            case 0 -> 0.0;
            case 1 -> (random.nextDouble() - 0.5) * 1.0E-4;
            case 2 -> (random.nextDouble() - 0.5) * 3.0;
            default -> (random.nextDouble() - 0.5) * 0.4;
        };
    }

    public static void main(final String[] args) throws Exception {
        checkMissingTypes();
        final Random random = new Random(args.length > 1 ? Long.parseLong(args[1]) : 1);
        final long rounds = Long.parseLong(args[0]);
        long visits = 0;
        for (long i = 0; i < rounds; i++) {
            final double scale = random.nextInt(4) == 0 ? 3.0E7 : 200;
            final double half = SIZES[random.nextInt(SIZES.length)] / 2, height = SIZES[random.nextInt(SIZES.length)];
            // The feet, a side or the head may be the part that lies on a border.
            final double x = near(random, (random.nextDouble() - 0.5) * scale) + (random.nextBoolean() ? half : -half);
            final double y = near(random, random.nextDouble() * 300) - (random.nextInt(3) == 0 ? height : 0);
            final double z = near(random, (random.nextDouble() - 0.5) * scale) + (random.nextBoolean() ? half : -half);
            final Vec3 from = new Vec3(x, y, z);
            Vec3 to = from.add(step(random), step(random), step(random));
            if (random.nextInt(3) == 0) to = new Vec3(to.x, near(random, to.y), to.z);
            final AABB one = box(from, half, height), other = box(to, half, height);
            final int minX = TouchedBlocks.first(one.minX, other.minX), minY = TouchedBlocks.first(one.minY, other.minY), minZ = TouchedBlocks.first(one.minZ, other.minZ);
            final int maxX = TouchedBlocks.last(one.maxX, other.maxX), maxY = TouchedBlocks.last(one.maxY, other.maxY), maxZ = TouchedBlocks.last(one.maxZ, other.maxZ);
            final long[] seen = new long[1];
            final BlockGetter.BlockStepVisitor visitor = (pos, iteration) -> {
                seen[0]++;
                if (pos.getX() < minX || pos.getX() > maxX || pos.getY() < minY || pos.getY() > maxY || pos.getZ() < minZ || pos.getZ() > maxZ) outside++;
                return true;
            };
            // The server moves an entity in one piece or along one axis after the other, and may look at the end once more.
            search(from, to, half, height, visitor);
            search(to, to, half, height, visitor);
            final int first = random.nextInt(3), second = (first + 1 + random.nextInt(2)) % 3;
            Vec3 pos = from;
            for (final int axis : new int[]{first, second, 3 - first - second}) {
                final Vec3 next = pos.add(axis == 0 ? to.x - from.x : 0, axis == 1 ? to.y - from.y : 0, axis == 2 ? to.z - from.z : 0);
                search(pos, next, half, height, visitor);
                pos = next;
            }
            visits += seen[0];
            if (outside > 0) throw new AssertionError("a visited block is outside: from " + from + " to " + to + " half width " + half + " height " + height);
        }
        System.out.println("PASS TouchedBlockChecks, " + rounds + " movements, " + visits + " visited blocks");
    }

    private static AABB box(final Vec3 pos, final double half, final double height) {
        return new AABB(pos.x - half, pos.y, pos.z - half, pos.x + half, pos.y + height, pos.z + half);
    }

    private static void search(final Vec3 from, final Vec3 to, final double half, final double height, final BlockGetter.BlockStepVisitor visitor) {
        BlockGetter.forEachBlockIntersectedBetween(from, to, box(to, half, height).deflate(1.0E-5F), visitor);
    }
}
