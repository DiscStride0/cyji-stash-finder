package com.cyji.stashfinder.stash;

import java.util.List;

/** Everything that goes into one Discord report. */
public record StashData(int x, int y, int z, String dimension, int doubleChests, int singleChests,
                        int shulkers, int enderChests, String owner, List<Voxel> voxels) {
    /** One block of the rendering. */
    public record Voxel(int x, int y, int z, int rgb, Kind kind) {}

    public enum Kind { BLOCK, GLASS, CHEST, SHULKER, ENDER_CHEST, SIGN }
}
