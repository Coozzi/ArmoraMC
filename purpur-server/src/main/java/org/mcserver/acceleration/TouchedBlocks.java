package org.mcserver.acceleration;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.debug.DebugSubscriptions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Every tick the server collects all blocks that an entity touched on its way, in case one of them does something to it, such as
 * fire, a cobweb or water. Nearly all of them do nothing. This class first looks at every block in and around the way. If none of
 * them can do anything, for no movement of this tick, the search has no result and is skipped.
 *
 * <p>The box it looks at is slightly larger than what the search can visit, see {@code TouchedBlockChecks}. In every doubtful case
 * the answer is "maybe" and the original search runs. {@code -Darmoramc.disableTouchedBlockShortcut=true} always runs it.
 */
public final class TouchedBlocks {
    public static final boolean ENABLED = !Boolean.getBoolean("armoramc.disableTouchedBlockShortcut");
    /** The search moves the corners of its boxes by up to 0.00001 and rounds. */
    static final double MARGIN = 3.0E-5;
    private static final int MOST_BLOCKS = 64;

    /** Whether blocks of a class do nothing to an entity inside them. */
    private static final ClassValue<Boolean> HARMLESS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return !overrides(type, BlockBehaviour.class, "entityInside", BlockState.class, Level.class, net.minecraft.core.BlockPos.class, Entity.class,
                InsideBlockEffectApplier.class, boolean.class);
        }
    };
    /** Whether entities of a class ignore blocks that do nothing. Players do not, because entering any block can earn an advancement. */
    private static final ClassValue<Boolean> INDIFFERENT = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return !overrides(type, Entity.class, "onInsideBlock", BlockState.class)
                && (type.getName().startsWith("net.minecraft.") || !overrides(type, Entity.class, "makeBoundingBox", Vec3.class));
        }
    };

    private TouchedBlocks() {
    }

    /**
     * Whether a class between {@code type} and {@code base} declares the method again. Also true if the base has no such method, or
     * if a class of a plugin mentions types that do not exist here and so cannot be read.
     */
    static boolean overrides(final Class<?> type, final Class<?> base, final String name, final Class<?>... parameters) {
        try {
            base.getDeclaredMethod(name, parameters);
        } catch (final NoSuchMethodException | LinkageError e) {
            return true;
        }
        for (Class<?> c = type; c != null && c != base; c = c.getSuperclass()) {
            try {
                c.getDeclaredMethod(name, parameters);
                return true;
            } catch (final NoSuchMethodException e) {
                // look further up
            } catch (final LinkageError e) {
                return true;
            }
        }
        return false;
    }

    /** The answer for every state of a block. It is kept in the state. */
    public static boolean harmless(final BlockState state) {
        return state.isAir() || state.getFluidState().isEmpty() && HARMLESS.get(state.getBlock().getClass());
    }

    /** Whether the shortcut may be used for an entity at all. */
    public static boolean applies(final Entity entity) {
        return entity.level() instanceof final ServerLevel level && !level.captureTreeGeneration && INDIFFERENT.get(entity.getClass())
            && !level.getServer().debugSubscribers().hasAnySubscriberFor(DebugSubscriptions.ENTITY_BLOCK_INTERSECTIONS);
    }

    static int first(final double oneMin, final double otherMin) {
        return Mth.floor(Math.min(oneMin, otherMin) - MARGIN);
    }

    static int last(final double oneMax, final double otherMax) {
        return Mth.floor(Math.max(oneMax, otherMax) + MARGIN);
    }

    /** Whether no block in or around the boxes of an entity at both ends of a movement can do anything to it. */
    public static boolean allHarmless(final Level level, final AABB from, final AABB to) {
        final int minX = first(from.minX, to.minX), minY = first(from.minY, to.minY), minZ = first(from.minZ, to.minZ);
        final int maxX = last(from.maxX, to.maxX), maxY = last(from.maxY, to.maxY), maxZ = last(from.maxZ, to.maxZ);
        final long blocks = (maxX - (long) minX + 1) * (maxY - (long) minY + 1) * (maxZ - (long) minZ + 1);
        if (!(blocks > 0 && blocks <= MOST_BLOCKS)) return false;
        LevelChunk chunk = null;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (chunk == null || chunk.locX != x >> 4 || chunk.locZ != z >> 4) {
                    chunk = level.getChunkIfLoaded(x >> 4, z >> 4);
                    if (chunk == null) return false; // the search would load it
                }
                for (int y = minY; y <= maxY; y++) {
                    if (!chunk.getBlockStateFinal(x, y, z).armora$harmless()) return false;
                }
            }
        }
        return true;
    }
}
