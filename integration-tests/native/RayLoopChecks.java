import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;

/**
 * Follows rays through a world without blocks with the server's own search and checks that every search ends. A client decides where
 * some of these rays start and end. Before Paper 4b61d6d7, a tiny difference between both ends in one direction, below about 1E-308,
 * could make the search go on for ever. No step may jump over a block, and no ray may need more steps than there are blocks between
 * its ends. A ray that starts on the border of a block can see this block twice.
 */
public final class RayLoopChecks {
    private static final int RAYS = 200_000, ENDLESS = 1_000; // no ray here is longer than 9 blocks

    public static void main(String[] args) {
        final Random random = new Random(7);
        int endless = 0, wrong = 0;
        long steps = 0;
        String example = "";
        for (int ray = 0; ray < RAYS; ray++) {
            final double[] from = new double[3], to = new double[3];
            for (int i = 0; i < 3; i++) {
                from[i] = random.nextInt(3) == 0 ? random.nextInt(9) - 4 : random.nextDouble() * 8 - 4;
                to[i] = from[i] + switch (random.nextInt(6)) {
                    case 0 -> 0.0;
                    case 1 -> from[i] == 0.0 ? (random.nextBoolean() ? 1 : -1) * Double.MIN_VALUE * (1 + random.nextInt(1000)) : 1e-300;
                    default -> random.nextDouble() * 10 - 5;
                };
            }
            final int[] seen = {0, 0}; // steps, jumps
            final BlockPos.MutableBlockPos last = new BlockPos.MutableBlockPos();
            BlockGetter.traverseBlocks(new Vec3(from[0], from[1], from[2]), new Vec3(to[0], to[1], to[2]), last, (before, pos) -> {
                if (seen[0]++ > 0 && before.distManhattan(pos) > 1) seen[1]++;
                before.set(pos);
                return seen[0] > ENDLESS ? Boolean.TRUE : null;
            }, before -> Boolean.FALSE);
            int between = 7; // the first block, and one more in every direction at both ends, which the search moves a little
            for (int i = 0; i < 3; i++) between += Math.abs((int) Math.floor(to[i]) - (int) Math.floor(from[i]));
            if (seen[0] > ENDLESS) {
                if (endless++ == 0) example = java.util.Arrays.toString(from) + " to " + java.util.Arrays.toString(to);
            } else if (seen[1] > 0 || seen[0] > between) {
                wrong++;
            }
            steps += Math.min(seen[0], ENDLESS);
        }
        System.out.println(RAYS + " rays, " + steps + " steps, " + endless + " rays never end, " + wrong + " take a wrong way" + (endless > 0 ? ", for example " + example : ""));
        System.out.println(endless + wrong == 0 ? "PASS" : "FAIL");
        System.exit(endless + wrong == 0 ? 0 : 1);
    }
}
