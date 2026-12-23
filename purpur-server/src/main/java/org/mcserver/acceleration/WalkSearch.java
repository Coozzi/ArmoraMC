package org.mcserver.acceleration;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * What one path search of a walking mob already knows about the blocks around it.
 *
 * <p>A search asks for the same positions many times: a step on the ground looks at the 24 blocks around it, twice for a mob
 * that is two blocks tall, and its neighbours look at most of these blocks again. This keeps every answer until the search
 * ends: the type of a block, the type of a position with its surroundings, the type for the body of the mob, the height of
 * the floor, whether a block is air, and what a type costs this mob. Nothing is kept for the next search, so no block change
 * can make an answer wrong. The answers are the same as those of {@link WalkNodeEvaluator}, which decides everything else.
 *
 * <p>Only mobs with exactly that evaluator use this. Off by default. {@code -Darmoramc.walkSearch=true} turns it on.
 */
public final class WalkSearch {
    private static final PathType[] TYPES = PathType.values();
    /** A type and "not known yet" have to fit into five bits. */
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.walkSearch") && TYPES.length < 32;
    /** Test only: ask the original code every time as well, and count the answers that differ. */
    public static final boolean VERIFY = ENABLED && Boolean.getBoolean("armoramc.walkSearchVerify");

    // One int per position: three types, each plus one, then the height of the floor, whether the column is calm, and what
    // the block could be in the way of.
    private static final int TYPE = 31;
    private static final int SURROUNDED = 5;
    private static final int BODY = 10;
    private static final int FLOOR = 15;
    private static final int FLOOR_MASK = 7;
    private static final int CALM = 1 << 18;
    private static final int NOT_CALM = 1 << 19;
    private static final int OBSTACLE = 20;
    private static final int OBSTACLE_MASK = 3;
    private static final int AIR = 1;
    /** A block that is only in the way of what enters its own position. */
    private static final int WITHIN = 2;
    private static final int BEYOND = 3;

    /** Heights above the block below the feet, for the codes from 1. The code after these is a floatable fluid. */
    private static final double[] HEIGHTS = {0.0, 1.0, 0.5, 0.9375, 0.0625};
    private static final int FLUID = HEIGHTS.length + 1;
    private static final int OTHER = HEIGHTS.length + 2;

    /** The types that {@link WalkNodeEvaluator#checkNeighbourBlocks} looks for. */
    private static final int DANGERS = bit(PathType.DAMAGING) | bit(PathType.FIRE) | bit(PathType.LAVA) | bit(PathType.WATER)
        | bit(PathType.DAMAGE_CAUTIOUS);

    /** 16 x 4 x 16 positions. */
    private static final class Page {
        private final int x;
        private final int y;
        private final int z;
        private final int[] known = new int[1024];

        private Page(final int x, final int y, final int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    // A page that loses its place to another one is empty when it comes back.
    private final Page[] pages = new Page[1024];
    private Page last;
    private final float[] costs = new float[TYPES.length];
    /** {@link Mob#maxUpStep}, which looks up an attribute every time. */
    public final float step;

    private final WalkNodeEvaluator evaluator;
    private final PathfindingContext context;
    private final Mob mob;
    private final int width;
    private final int height;
    private final int lowest;
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();

    public WalkSearch(final WalkNodeEvaluator evaluator, final PathfindingContext context, final Mob mob, final int width, final int height) {
        this.evaluator = evaluator;
        this.context = context;
        this.mob = mob;
        this.width = width;
        this.height = height;
        this.lowest = context.level().getMinY() + 1;
        this.step = mob.maxUpStep();
        Arrays.fill(this.costs, Float.NaN);
        this.last = this.otherPage(mob.getBlockX() >> 4, mob.getBlockY() >> 2, mob.getBlockZ() >> 4);
    }

    private static int bit(final PathType type) {
        return 1 << type.ordinal();
    }

    private Page page(final int x, final int y, final int z) {
        final Page last = this.last;
        return last.x == x >> 4 && last.y == y >> 2 && last.z == z >> 4 ? last : this.otherPage(x >> 4, y >> 2, z >> 4);
    }

    private Page otherPage(final int x, final int y, final int z) {
        final int slot = x & 7 | (z & 7) << 3 | (y & 15) << 6;
        Page page = this.pages[slot];
        if (page == null || page.x != x || page.y != y || page.z != z) {
            page = new Page(x, y, z);
            this.pages[slot] = page;
        }
        this.last = page;
        return page;
    }

    private static int cell(final int x, final int y, final int z) {
        return (y & 3) << 8 | (z & 15) << 4 | x & 15;
    }

    /** {@link Mob#getPathfindingMalus}, which may ask the vehicle. */
    public float cost(final PathType type) {
        final float cost = this.costs[type.ordinal()];
        return cost == cost ? cost : (this.costs[type.ordinal()] = this.mob.getPathfindingMalus(type));
    }

    /** The type of the block alone. */
    private int block(final int x, final int y, final int z) {
        final int[] known = this.page(x, y, z).known;
        final int cell = cell(x, y, z);
        final int old = known[cell] & TYPE;
        if (old != 0) {
            return old - 1;
        }
        final int type = this.context.getPathTypeFromState(x, y, z).ordinal();
        known[cell] |= type + 1;
        return type;
    }

    /** {@link WalkNodeEvaluator#getPathType}: the block, the one below it, and the blocks around it. */
    private int surrounded(final int x, final int y, final int z) {
        final int[] known = this.page(x, y, z).known;
        final int cell = cell(x, y, z);
        final int old = known[cell] >> SURROUNDED & TYPE;
        if (old != 0) {
            return old - 1;
        }
        PathType type = TYPES[this.block(x, y, z)];
        if (type == PathType.OPEN && y >= this.lowest) {
            type = switch (TYPES[this.block(x, y - 1, z)]) {
                case OPEN, WATER, LAVA, WALKABLE -> PathType.OPEN;
                case FIRE -> PathType.FIRE;
                case DAMAGING -> PathType.DAMAGING;
                case STICKY_HONEY -> PathType.STICKY_HONEY;
                case POWDER_SNOW -> PathType.ON_TOP_OF_POWDER_SNOW;
                case DAMAGE_CAUTIOUS -> PathType.DAMAGE_CAUTIOUS;
                case TRAPDOOR -> PathType.ON_TOP_OF_TRAPDOOR;
                default -> this.calmAround(x, y, z)
                    ? PathType.WALKABLE
                    : WalkNodeEvaluator.checkNeighbourBlocks(this.context, x, y, z, PathType.WALKABLE);
            };
        }
        known[cell] |= type.ordinal() + 1 << SURROUNDED;
        return type.ordinal();
    }

    private boolean calmAround(final int x, final int y, final int z) {
        return this.calm(x - 1, y, z - 1) && this.calm(x - 1, y, z) && this.calm(x - 1, y, z + 1)
            && this.calm(x, y, z - 1) && this.calm(x, y, z + 1)
            && this.calm(x + 1, y, z - 1) && this.calm(x + 1, y, z) && this.calm(x + 1, y, z + 1);
    }

    /** Whether the block and the ones above and below it are no danger to a mob beside them. */
    private boolean calm(final int x, final int y, final int z) {
        final int[] known = this.page(x, y, z).known;
        final int cell = cell(x, y, z);
        final int old = known[cell] & (CALM | NOT_CALM);
        if (old != 0) {
            return old == CALM;
        }
        final boolean calm = ((1 << this.block(x, y - 1, z) | 1 << this.block(x, y, z) | 1 << this.block(x, y + 1, z)) & DANGERS) == 0;
        known[cell] |= calm ? CALM : NOT_CALM;
        return calm;
    }

    /** {@link WalkNodeEvaluator#getPathTypeOfMob} for the mob of this search. */
    public PathType body(final int x, final int y, final int z) {
        final int[] known = this.page(x, y, z).known;
        final int cell = cell(x, y, z);
        final int old = known[cell] >> BODY & TYPE;
        if (old != 0) {
            return TYPES[old - 1];
        }
        final PathType type = this.findBody(x, y, z);
        known[cell] |= type.ordinal() + 1 << BODY;
        return type;
    }

    private PathType findBody(final int x, final int y, final int z) {
        final int types = this.touched(x, y, z);
        if (Integer.bitCount(types) == 1) {
            return TYPES[Integer.numberOfTrailingZeros(types)];
        }
        if ((types & bit(PathType.FENCE)) != 0) {
            return PathType.FENCE;
        }
        if ((types & bit(PathType.UNPASSABLE_RAIL)) != 0) {
            return PathType.UNPASSABLE_RAIL;
        }

        PathType worst = PathType.BLOCKED;
        float highest = this.cost(worst);
        for (int rest = types; rest != 0; rest &= rest - 1) {
            final PathType type = TYPES[Integer.numberOfTrailingZeros(rest)];
            final float malus = this.cost(type);
            if (malus < 0.0F) {
                return type;
            }
            if (malus >= highest) {
                highest = malus;
                worst = type;
            }
        }

        final PathType feet = TYPES[this.surrounded(x, y, z)];
        if (this.width > 1) {
            return this.cost(feet) < highest && this.cost(PathType.BIG_MOBS_CLOSE_TO_DANGER) < highest
                ? PathType.BIG_MOBS_CLOSE_TO_DANGER
                : worst;
        }
        return feet == PathType.OPEN && worst != PathType.OPEN && highest == 0.0F ? PathType.OPEN : worst;
    }

    /** {@link WalkNodeEvaluator#getPathTypeWithinMobBB} as one bit per type. */
    private int touched(final int x, final int y, final int z) {
        int types = 0;
        for (int dx = 0; dx < this.width; dx++) {
            for (int dy = 0; dy < this.height; dy++) {
                for (int dz = 0; dz < this.width; dz++) {
                    PathType type = TYPES[this.surrounded(x + dx, y + dy, z + dz)];
                    if (type == PathType.DOOR_WOOD_CLOSED && this.evaluator.canOpenDoors() && this.evaluator.canPassDoors()) {
                        type = PathType.WALKABLE_DOOR;
                    } else if (type == PathType.DOOR_OPEN && !this.evaluator.canPassDoors()) {
                        type = PathType.BLOCKED;
                    } else if (type == PathType.RAIL && !this.onRail()) {
                        type = PathType.UNPASSABLE_RAIL;
                    }
                    types |= bit(type);
                }
            }
        }
        return types;
    }

    private boolean onRail() {
        final BlockPos mob = this.mob.blockPosition();
        return this.surrounded(mob.getX(), mob.getY(), mob.getZ()) == PathType.RAIL.ordinal()
            || this.surrounded(mob.getX(), mob.getY() - 1, mob.getZ()) == PathType.RAIL.ordinal();
    }

    /** {@link WalkNodeEvaluator#getFloorLevel}: where the feet are when the mob stands at this position. */
    public double floor(final int x, final int y, final int z) {
        final int[] known = this.page(x, y, z).known;
        final int cell = cell(x, y, z);
        int code = known[cell] >> FLOOR & FLOOR_MASK;
        if (code == 0) {
            code = this.findFloor(x, y, z);
            known[cell] |= code << FLOOR;
        }
        if (code < FLUID) {
            return y - 1 + HEIGHTS[code - 1];
        }
        return code == FLUID ? y + 0.5 : WalkNodeEvaluator.getFloorLevel(this.context.level(), this.position.set(x, y, z));
    }

    private int findFloor(final int x, final int y, final int z) {
        final CollisionGetter level = this.context.level();
        if (this.evaluator.canFloat() && level.getFluidState(this.position.set(x, y, z)).is(FluidTags.ENTITY_FLOATABLE)) {
            return FLUID;
        }
        this.position.set(x, y - 1, z);
        final VoxelShape shape = level.getBlockState(this.position).getCollisionShape(level, this.position);
        final double height = shape.isEmpty() ? 0.0 : shape.max(Direction.Axis.Y);
        for (int i = 0; i < HEIGHTS.length; i++) {
            if (height == HEIGHTS[i]) {
                return i + 1;
            }
        }
        return OTHER;
    }

    /**
     * Whether a box only touches air, among the positions that {@link BlockCollisions} looks at. Then no block is in its way.
     * Otherwise the original check has to find out.
     */
    public boolean onlyAir(final AABB box) {
        final int x0 = Mth.floor(box.minX - 1.0E-7) - 1;
        final int x1 = Mth.floor(box.maxX + 1.0E-7) + 1;
        final int y0 = Mth.floor(box.minY - 1.0E-7) - 1;
        final int y1 = Mth.floor(box.maxY + 1.0E-7) + 1;
        final int z0 = Mth.floor(box.minZ - 1.0E-7) - 1;
        final int z1 = Mth.floor(box.maxZ + 1.0E-7) + 1;
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    final int sides = (x == x0 || x == x1 ? 1 : 0) + (y == y0 || y == y1 ? 1 : 0) + (z == z0 || z == z1 ? 1 : 0);
                    if (sides == 3) {
                        continue;
                    }
                    final int obstacle = this.obstacle(x, y, z);
                    if (obstacle == BEYOND || obstacle == WITHIN && sides == 0) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private int obstacle(final int x, final int y, final int z) {
        final int[] known = this.page(x, y, z).known;
        final int cell = cell(x, y, z);
        int obstacle = known[cell] >> OBSTACLE & OBSTACLE_MASK;
        if (obstacle == 0) {
            final BlockState state = this.context.getBlockState(this.position.set(x, y, z));
            obstacle = state.isAir() ? AIR : state.hasLargeCollisionShape() || state.is(Blocks.MOVING_PISTON) ? BEYOND : WITHIN;
            known[cell] |= obstacle << OBSTACLE;
        }
        return obstacle;
    }

    private static final int BODIES = 0;
    private static final int FLOORS = 1;
    private static final int BOXES = 2;
    private static final int DIFFERENCES = 3;
    private static final int OUTDATED = 4;
    private static final AtomicLongArray COUNTS = new AtomicLongArray(OUTDATED + 1);

    /** Test only: counts one answer about the body. */
    public static void comparedBody(final boolean same) {
        compared(BODIES, same);
    }

    /** Test only: counts one answer about the floor. */
    public static void comparedFloor(final boolean same) {
        compared(FLOORS, same);
    }

    /** Test only: counts one box that touches nothing but air. */
    public static void comparedBox(final boolean same) {
        compared(BOXES, same);
    }

    /** Test only: counts the types of blocks that the cache of the world still has although the block changed. */
    public static void comparedBlock(final boolean same) {
        if (!same) {
            COUNTS.getAndIncrement(OUTDATED);
        }
    }

    private static void compared(final int answer, final boolean same) {
        COUNTS.getAndIncrement(answer);
        if (!same) {
            COUNTS.getAndIncrement(DIFFERENCES);
        }
    }

    /** Test only. */
    public static String status() {
        return "bodies=" + COUNTS.get(BODIES) + " floors=" + COUNTS.get(FLOORS) + " boxes=" + COUNTS.get(BOXES) + " walkDifferences=" + COUNTS.get(DIFFERENCES)
            + " outdated=" + COUNTS.get(OUTDATED);
    }
}
