package org.mcserver.acceleration;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.SignalGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.Redstone;

/**
 * The lookups behind redstone power, with one movable position instead of a new object for every block. A single change of a wire
 * causes dozens of these lookups. Every method gives the same answer as the original. The order of block updates is untouched.
 * {@code -Darmoramc.disableSignalPositionReuse=true} brings the original lookups back.
 */
public final class RedstoneSignals {
    public static final boolean ENABLED = !Boolean.getBoolean("armoramc.disableSignalPositionReuse");
    private static final Direction[] SIDES = Direction.values(); // down, up, north, south, west, east, as in the original

    private RedstoneSignals() {
    }

    /** {@link SignalGetter#getDirectSignalTo} */
    public static int directSignalTo(final SignalGetter level, final BlockPos pos) {
        final BlockPos.MutableBlockPos near = new BlockPos.MutableBlockPos();
        int best = 0;
        for (final Direction side : SIDES) {
            best = Math.max(best, level.getDirectSignal(near.setWithOffset(pos, side), side));
            if (best >= Redstone.SIGNAL_MAX) return best;
        }
        return best;
    }

    /** {@link SignalGetter#hasNeighborSignal} */
    public static boolean hasNeighborSignal(final SignalGetter level, final BlockPos pos) {
        final BlockPos.MutableBlockPos near = new BlockPos.MutableBlockPos();
        for (final Direction side : SIDES) if (level.getSignal(near.setWithOffset(pos, side), side) > 0) return true;
        return false;
    }

    /** {@link SignalGetter#getBestNeighborSignal} */
    public static int bestNeighborSignal(final SignalGetter level, final BlockPos pos) {
        final BlockPos.MutableBlockPos near = new BlockPos.MutableBlockPos();
        int best = Redstone.SIGNAL_MIN;
        for (final Direction side : SIDES) {
            final int signal = level.getSignal(near.setWithOffset(pos, side), side);
            if (signal >= Redstone.SIGNAL_MAX) return Redstone.SIGNAL_MAX;
            if (signal > best) best = signal;
        }
        return best;
    }

    /** The power that a wire gets from the wires beside it, one step above and one step below. */
    public static int incomingWireSignal(final BlockGetter level, final BlockPos pos, final Block wire) {
        final BlockPos.MutableBlockPos near = new BlockPos.MutableBlockPos();
        int best = 0;
        boolean known = false, covered = false; // whether the block above the wire cuts it off
        for (int i = 2; i < SIDES.length; i++) {
            final BlockState state = level.getBlockState(near.setWithOffset(pos, SIDES[i]));
            best = Math.max(best, power(state, wire));
            if (state.isRedstoneConductor(level, near)) {
                if (!known) {
                    known = true;
                    near.setWithOffset(pos, Direction.UP);
                    covered = level.getBlockState(near).isRedstoneConductor(level, near);
                    near.setWithOffset(pos, SIDES[i]);
                }
                if (!covered) best = Math.max(best, power(level.getBlockState(near.move(Direction.UP)), wire));
            } else {
                best = Math.max(best, power(level.getBlockState(near.move(Direction.DOWN)), wire));
            }
        }
        return Math.max(0, best - 1);
    }

    private static int power(final BlockState state, final Block wire) {
        return state.is(wire) ? state.getValue(RedstoneWireBlock.POWER) : 0;
    }

    /**
     * Whether a wire powers the block at one of its four sides. The original builds the whole block state of the wire for this. A
     * side counts as connected if something there connects, or if the wire runs straight towards it, or if it is a cross.
     */
    public static boolean wirePowers(final BlockGetter level, final BlockState state, final BlockPos pos, final Direction side) {
        final BlockPos.MutableBlockPos near = new BlockPos.MutableBlockPos();
        final boolean open = !level.getBlockState(near.setWithOffset(pos, Direction.UP)).isRedstoneConductor(level, pos);
        if (connects(level, pos, side, open, near)) return true;
        final Direction turn = side.getClockWise();
        if (connects(level, pos, turn, open, near) || connects(level, pos, turn.getOpposite(), open, near)) return false;
        return !isDot(state) || connects(level, pos, side.getOpposite(), open, near);
    }

    private static boolean isDot(final BlockState state) {
        return !state.getValue(RedstoneWireBlock.NORTH).isConnected() && !state.getValue(RedstoneWireBlock.SOUTH).isConnected()
            && !state.getValue(RedstoneWireBlock.EAST).isConnected() && !state.getValue(RedstoneWireBlock.WEST).isConnected();
    }

    /** Whether something at a side of a wire connects to it: beside it, one step above or one step below. */
    private static boolean connects(final BlockGetter level, final BlockPos pos, final Direction side, final boolean open, final BlockPos.MutableBlockPos near) {
        final BlockState state = level.getBlockState(near.setWithOffset(pos, side));
        if (open && (state.getBlock() instanceof TrapDoorBlock || state.isFaceSturdy(level, near, Direction.UP) || state.is(Blocks.HOPPER))) {
            near.move(Direction.UP);
            if (level.getBlockState(near).shouldRedstoneWireConnectTo(level, near, null)) return true;
            near.move(Direction.DOWN);
        }
        if (state.shouldRedstoneWireConnectTo(level, near, side)) return true;
        if (state.isRedstoneConductor(level, near)) return false;
        near.move(Direction.DOWN);
        return level.getBlockState(near).shouldRedstoneWireConnectTo(level, near, null);
    }
}
