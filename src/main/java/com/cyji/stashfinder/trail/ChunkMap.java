package com.cyji.stashfinder.trail;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Everything we have learned about chunks this session: old (generated before) or new. */
public final class ChunkMap {
    private final Map<Long, Boolean> old = new HashMap<>();
    /** Chunks of trails already flown, so the search does not pick them up again. */
    private final Set<Long> followed = new HashSet<>();

    public static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    /**
     * Only the first sighting counts: a chunk our own flight generated looks "old" the next time
     * it is loaded, and we must not chase our own trail.
     */
    public void put(int x, int z, boolean isOld) {
        old.putIfAbsent(key(x, z), isOld);
    }

    public boolean isKnown(int x, int z) {
        return old.containsKey(key(x, z));
    }

    /** Raw classification; false if unknown. */
    public boolean isOldRaw(int x, int z) {
        return Boolean.TRUE.equals(old.get(key(x, z)));
    }

    /**
     * Old, with single-chunk noise smoothed out: a "new" chunk with 6 or more old neighbours is
     * treated as old (a player mining in an old chunk can make it look freshly generated).
     */
    public boolean isOld(int x, int z) {
        Boolean value = old.get(key(x, z));
        if (value == null) return false;
        if (value) return true;
        int neighbours = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if ((dx != 0 || dz != 0) && isOldRaw(x + dx, z + dz)) neighbours++;
            }
        }
        return neighbours >= 6;
    }

    public void markFollowed(int x, int z, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (isOld(x + dx, z + dz)) followed.add(key(x + dx, z + dz));
            }
        }
    }

    public boolean isFollowed(int x, int z) {
        return followed.contains(key(x, z));
    }

    public void save(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
            out.writeInt(old.size());
            for (Map.Entry<Long, Boolean> e : old.entrySet()) {
                out.writeLong(e.getKey());
                out.writeByte((e.getValue() ? 1 : 0) | (followed.contains(e.getKey()) ? 2 : 0));
            }
        }
    }

    public void load(Path file) throws IOException {
        clear();
        if (!Files.exists(file)) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            for (int i = in.readInt(); i > 0; i--) {
                long key = in.readLong();
                int flags = in.readByte();
                old.put(key, (flags & 1) != 0);
                if ((flags & 2) != 0) followed.add(key);
            }
        }
    }

    public void clear() {
        old.clear();
        followed.clear();
    }
}
