import java.lang.reflect.Field;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.*;

/**
 * Block states with equal shapes may share one shape object. Compares the shapes that every block state keeps with
 * freshly made ones: the class, all boxes, the coordinates on every axis and what a moving box meets.
 */
public final class ShapeSharingChecks {
    private static Object read(final Class<?> type, final String name, final Object from) throws Exception {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(from);
    }

    private static String describe(final VoxelShape shape) {
        final StringBuilder out = new StringBuilder(shape.getClass().getName());
        for (final Direction.Axis axis : Direction.Axis.values()) {
            out.append(' ').append(shape.getCoords(axis));
        }
        for (final AABB box : shape.toAabbs()) {
            out.append(' ').append(box);
        }
        return out.append(' ').append(shape.isEmpty()).append(Block.isShapeFullBlock(shape)).toString();
    }

    /** How far boxes at random places can move along every axis before they meet the shape. */
    private static double[] moves(final VoxelShape shape, final long seed) {
        final Random random = new Random(seed);
        final double[] out = new double[24];
        for (int i = 0; i < out.length; i++) {
            final double x = random.nextDouble() * 3 - 1, y = random.nextDouble() * 3 - 1, z = random.nextDouble() * 3 - 1;
            out[i] = shape.collide(Direction.Axis.values()[i % 3], new AABB(x, y, z, x + 0.6, y + 0.6, z + 0.6), random.nextDouble() * 4 - 2);
        }
        return out;
    }

    public static void main(final String[] args) throws Exception {
        final java.io.PrintStream print = System.out;
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        final Class<?> base = BlockBehaviour.BlockStateBase.class;
        final Class<?> cacheType = Class.forName(base.getName() + "$Cache");
        final Set<VoxelShape> objects = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<String> different = new HashSet<>();
        int states = 0, shapes = 0, wrong = 0;
        for (final BlockState state : Block.BLOCK_STATE_REGISTRY) {
            states++;
            final List<VoxelShape[]> pairs = new ArrayList<>();
            final Object cache = read(base, "cache", state);
            if (cache != null) {
                pairs.add(new VoxelShape[]{(VoxelShape) read(cacheType, "collisionShape", cache),
                    shape(state)});
            }
            final VoxelShape occlusion = (VoxelShape) read(base, "occlusionShape", state);
            final VoxelShape freshOcclusion = state.canOcclude() ? occlusion(state) : Shapes.empty();
            pairs.add(new VoxelShape[]{occlusion, freshOcclusion});
            final VoxelShape[] faces = (VoxelShape[]) read(base, "occlusionShapesByFace", state);
            for (final Direction direction : Direction.values()) {
                pairs.add(new VoxelShape[]{faces[direction.ordinal()], freshOcclusion.isEmpty() ? Shapes.empty() : freshOcclusion.getFaceShape(direction)});
            }
            for (final VoxelShape[] pair : pairs) {
                shapes++;
                objects.add(pair[0]);
                final String kept = describe(pair[0]);
                different.add(kept);
                if (!kept.equals(describe(pair[1])) || !Arrays.equals(moves(pair[0], shapes), moves(pair[1], shapes))) {
                    if (wrong++ < 5) {
                        print.println("WRONG: " + state + " keeps " + kept + " instead of " + describe(pair[1]));
                    }
                }
            }
        }
        print.printf("%d block states with %d shapes: %d objects for %d different shapes%n", states, shapes, objects.size(), different.size());
        print.println(wrong == 0 ? "PASS: every block state keeps the shape that its block makes" : "FAIL: " + wrong + " shapes");
        System.exit(wrong == 0 ? 0 : 1);
    }

    private static final java.lang.reflect.Method COLLISION = method("getCollisionShape", BlockState.class, net.minecraft.world.level.BlockGetter.class, BlockPos.class, CollisionContext.class);
    private static final java.lang.reflect.Method OCCLUSION = method("getOcclusionShape", BlockState.class);

    private static java.lang.reflect.Method method(final String name, final Class<?>... parameters) {
        try {
            final java.lang.reflect.Method method = BlockBehaviour.class.getDeclaredMethod(name, parameters);
            method.setAccessible(true);
            return method;
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static VoxelShape shape(final BlockState state) throws Exception {
        return (VoxelShape) COLLISION.invoke(state.getBlock(), state, EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty());
    }

    private static VoxelShape occlusion(final BlockState state) throws Exception {
        return (VoxelShape) OCCLUSION.invoke(state.getBlock(), state);
    }
}
