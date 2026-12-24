package com.cyji.stashfinder.trail;

import net.minecraft.block.BlockState;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.PalettedContainer;
import net.minecraft.world.chunk.WorldChunk;

import java.util.HashSet;
import java.util.Set;

/**
 * Tells old chunks from freshly generated ones by their block palettes.
 *
 * A freshly generated chunk usually still lists block types in a section palette that no longer
 * appear in the section (air that was filled with stone, for example). A chunk that has been saved
 * to disk and loaded again has its palettes repacked, so every entry is used.
 *
 * This is a heuristic: servers that rewrite chunk data (anti-xray) or unusual server software can
 * defeat it. Turn on "show-chunks" and check it against places you know.
 */
public final class ChunkClassifier {
    private ChunkClassifier() {}

    public static boolean isOld(WorldChunk chunk) {
        for (ChunkSection section : chunk.getSectionArray()) {
            if (hasUnusedPaletteEntry(section.getBlockStateContainer())) return false;
        }
        return true;
    }

    private static boolean hasUnusedPaletteEntry(PalettedContainer<BlockState> container) {
        // the global palette used by very mixed sections answers "true" to everything; skip it
        if (container.hasAny(state -> false)) return false;

        Set<BlockState> used = new HashSet<>();
        container.count((state, count) -> used.add(state));
        // hasAny walks the palette itself, including entries that no block uses
        return container.hasAny(state -> !used.contains(state));
    }
}
