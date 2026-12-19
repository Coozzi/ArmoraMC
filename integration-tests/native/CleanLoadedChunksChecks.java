package org.mcserver.acceleration;

import java.util.Arrays;

/** Standalone decision, counter and flag-isolation checks for CleanLoadedChunks. */
public final class CleanLoadedChunksChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static boolean callWithFlipped(int index) {
        boolean[] flags = new boolean[16];
        Arrays.fill(flags, true);
        if (index >= 0) flags[index] = false;
        return CleanLoadedChunks.canMarkClean(
                flags[0], flags[1], flags[2], flags[3],
                flags[4], flags[5], flags[6], flags[7],
                flags[8], flags[9], flags[10], flags[11],
                flags[12], flags[13], flags[14], flags[15]);
    }

    public static void main(String[] args) {
        boolean expectedEnabled = args.length == 0 ? false : Boolean.parseBoolean(args[0]);
        boolean expectedTrack = args.length == 0 ? false : Boolean.parseBoolean(args[1]);
        check(CleanLoadedChunks.ENABLED == expectedEnabled);
        check(CleanLoadedChunks.TRACK == expectedTrack);
        check(CleanLoadedChunks.ACTIVE == (expectedEnabled || expectedTrack));

        check(callWithFlipped(-1));
        for (int i = 0; i < 16; i++) {
            check(!callWithFlipped(i));
        }

        check(CleanLoadedChunks.shouldClearOnLoad(true) == expectedEnabled);
        check(!CleanLoadedChunks.shouldClearOnLoad(false));
        check(CleanLoadedChunks.shouldInitEntitySaveNull(true) == expectedEnabled);
        check(!CleanLoadedChunks.shouldInitEntitySaveNull(false));
        CleanLoadedChunks.entitySaveSkipped();

        long[] expected = !expectedTrack ? new long[] {0, 0, 0, 0, 0}
                : expectedEnabled ? new long[] {2, 1, 1, 1, 1}
                : new long[] {2, 0, 2, 0, 1};
        check(Arrays.equals(CleanLoadedChunks.counters(), expected));
        String status = CleanLoadedChunks.status();
        check(status.startsWith(expectedEnabled ? "clean " : "default "));
        check(status.contains("chunksLoaded=" + expected[0]));
        check(status.contains("chunksCleaned=" + expected[1]));
        check(status.contains("chunksKeptDirty=" + expected[2]));
        check(status.contains("entitiesAbsent=" + expected[3]));
        check(status.contains("entityNullSkipped=" + expected[4]));
        System.out.println("PASS clean-loaded-chunks checks enabled=" + expectedEnabled + " track=" + expectedTrack);
    }
}
