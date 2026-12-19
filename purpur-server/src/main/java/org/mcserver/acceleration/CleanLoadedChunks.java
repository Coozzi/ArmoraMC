package org.mcserver.acceleration;

import java.util.concurrent.atomic.LongAdder;

/**
 * Optional tracking to avoid leaving cleanly disk-loaded chunks and absent
 * entity chunks marked dirty on their first save. Default OFF.
 */
public final class CleanLoadedChunks {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.cleanLoadedChunks");
    public static final boolean TRACK = Boolean.getBoolean("armoramc.trackCleanLoadedChunks");
    public static final boolean ACTIVE = ENABLED || TRACK;

    private static final LongAdder chunksLoaded = new LongAdder();
    private static final LongAdder chunksCleaned = new LongAdder();
    private static final LongAdder chunksKeptDirty = new LongAdder();
    private static final LongAdder entitiesAbsent = new LongAdder();
    private static final LongAdder entityNullSkipped = new LongAdder();

    private CleanLoadedChunks() {}

    /** Returns true only when every clean-load safety condition holds. */
    public static boolean canMarkClean(
            boolean currentVersion,
            boolean noUpgrade,
            boolean fullStatus,
            boolean matchingPos,
            boolean lightCorrect,
            boolean noUpgradeData,
            boolean noBlending,
            boolean noRetrogen,
            boolean noLegacyEntities,
            boolean noBlockEntities,
            boolean noRawTicks,
            boolean noPostProcessing,
            boolean validPdc,
            boolean validSections,
            boolean validHeightmaps,
            boolean validStructures) {
        return currentVersion
                && noUpgrade
                && fullStatus
                && matchingPos
                && lightCorrect
                && noUpgradeData
                && noBlending
                && noRetrogen
                && noLegacyEntities
                && noBlockEntities
                && noRawTicks
                && noPostProcessing
                && validPdc
                && validSections
                && validHeightmaps
                && validStructures;
    }

    public static boolean shouldClearOnLoad(boolean clean) {
        boolean cleared = ENABLED && clean;
        if (TRACK) {
            chunksLoaded.increment();
            if (cleared) {
                chunksCleaned.increment();
            } else {
                chunksKeptDirty.increment();
            }
        }
        return cleared;
    }

    public static boolean shouldInitEntitySaveNull(boolean absentOnDisk) {
        boolean initNull = ENABLED && absentOnDisk;
        if (TRACK && initNull) {
            entitiesAbsent.increment();
        }
        return initNull;
    }

    public static void entitySaveSkipped() {
        if (TRACK) {
            entityNullSkipped.increment();
        }
    }

    public static long[] counters() {
        return new long[] {
            chunksLoaded.sum(),
            chunksCleaned.sum(),
            chunksKeptDirty.sum(),
            entitiesAbsent.sum(),
            entityNullSkipped.sum()
        };
    }

    public static String status() {
        return (ENABLED ? "clean" : "default")
                + " chunksLoaded=" + chunksLoaded.sum()
                + " chunksCleaned=" + chunksCleaned.sum()
                + " chunksKeptDirty=" + chunksKeptDirty.sum()
                + " entitiesAbsent=" + entitiesAbsent.sum()
                + " entityNullSkipped=" + entityNullSkipped.sum();
    }
}
