package com.cyji.stashfinder.trail;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds and follows trails of old chunks. Pure Java (no Minecraft classes) so it can be tested alone.
 * All coordinates are chunk coordinates; directions are (x, z) unit vectors.
 */
public final class TrailAnalyzer {
    /** How much of the loaded area around us is old. */
    public record Density(int known, int old, int nearbyOld) {
        public double oldFraction() {
            return known == 0 ? 0 : (double) old / known;
        }
    }

    /** A trail found while searching: its axis (either sign) and a point on it. */
    public record Found(double dirX, double dirZ, double chunkX, double chunkZ, double length) {}

    public enum Status {
        /** Keep flying to the target. */
        FOLLOW,
        /** Nothing old continues ahead into unexplored chunks. Target is the last chunk of the trail. */
        END,
        /** No old chunk anywhere near us. */
        LOST
    }

    /** {@code atEnd} is only true for END once we are actually over the last chunk of the trail. */
    public record Step(Status status, int targetX, int targetZ, int branches, boolean atEnd) {}

    private static final int[][] FOUR = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final double FORWARD_COS = Math.cos(Math.toRadians(100));

    private TrailAnalyzer() {}

    public static Density density(ChunkMap map, int cx, int cz, int radius) {
        int known = 0, old = 0, nearby = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius || !map.isKnown(cx + dx, cz + dz)) continue;
                known++;
                if (map.isOld(cx + dx, cz + dz)) {
                    old++;
                    if (!map.isFollowed(cx + dx, cz + dz)) nearby++;
                }
            }
        }
        return new Density(known, old, nearby);
    }

    /**
     * Looks for a long, thin group of old chunks with new chunks on both sides of it.
     * Returns null if there is none (nothing old, everything old, or only blobs and region edges).
     */
    public static Found find(ChunkMap map, int cx, int cz, int radius, int minLength) {
        Set<Long> seen = new HashSet<>();
        Found best = null;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = cx + dx, z = cz + dz;
                if (!inside(x, z, cx, cz, radius) || !candidate(map, x, z) || !seen.add(ChunkMap.key(x, z))) continue;

                List<int[]> group = new ArrayList<>();
                ArrayDeque<int[]> queue = new ArrayDeque<>();
                queue.add(new int[]{x, z});
                while (!queue.isEmpty()) {
                    int[] cell = queue.poll();
                    group.add(cell);
                    for (int ox = -1; ox <= 1; ox++) {
                        for (int oz = -1; oz <= 1; oz++) {
                            int nx = cell[0] + ox, nz = cell[1] + oz;
                            if (inside(nx, nz, cx, cz, radius) && candidate(map, nx, nz) && seen.add(ChunkMap.key(nx, nz))) {
                                queue.add(new int[]{nx, nz});
                            }
                        }
                    }
                }

                Found found = measure(map, group, cx, cz, radius, minLength);
                if (found != null && (best == null || found.length() > best.length())) best = found;
            }
        }
        return best;
    }

    private static boolean candidate(ChunkMap map, int x, int z) {
        return map.isOld(x, z) && !map.isFollowed(x, z);
    }

    private static boolean inside(int x, int z, int cx, int cz, int radius) {
        int dx = x - cx, dz = z - cz;
        return dx * dx + dz * dz <= radius * radius;
    }

    private static Found measure(ChunkMap map, List<int[]> group, int cx, int cz, int radius, int minLength) {
        if (group.size() < minLength) return null;

        double mx = 0, mz = 0;
        for (int[] c : group) {
            mx += c[0];
            mz += c[1];
        }
        mx /= group.size();
        mz /= group.size();

        double xx = 0, zz = 0, xz = 0;
        for (int[] c : group) {
            double x = c[0] - mx, z = c[1] - mz;
            xx += x * x;
            zz += z * z;
            xz += x * z;
        }

        // principal axis of the 2x2 covariance matrix
        double angle = 0.5 * Math.atan2(2 * xz, xx - zz);
        double ux = Math.cos(angle), uz = Math.sin(angle);
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE, major = 0, minor = 0;
        for (int[] c : group) {
            double along = (c[0] - mx) * ux + (c[1] - mz) * uz;
            double across = -(c[0] - mx) * uz + (c[1] - mz) * ux;
            min = Math.min(min, along);
            max = Math.max(max, along);
            major += along * along;
            minor += across * across;
        }
        double length = max - min + 1;
        if (length < minLength || major < 2.0 * Math.max(minor, 0.25)) return null;

        // a real trail has new terrain on both sides; the edge of a big explored region does not
        double halfWidth = group.size() / length / 2.0;
        int left = 0, right = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = cx + dx, z = cz + dz;
                if (!inside(x, z, cx, cz, radius) || !map.isKnown(x, z) || map.isOld(x, z)) continue;
                double along = (x - mx) * ux + (z - mz) * uz;
                double across = -(x - mx) * uz + (z - mz) * ux;
                if (along < min || along > max || Math.abs(across) > halfWidth + 4) continue;
                if (across > 0) left++;
                else right++;
            }
        }
        int needed = Math.max(4, (int) (length / 2));
        if (left < needed || right < needed) return null;

        return new Found(ux, uz, mx, mz, length);
    }

    /**
     * One step of trail following. Walks the connected old chunks around us and looks for places
     * where they run on into chunks we have not seen yet, ahead of our heading. Two separate such
     * places means the trail split: the one best lined up with our heading wins.
     */
    public static Step follow(ChunkMap map, int cx, int cz, double headX, double headZ, int radius) {
        Step strict = follow(map, cx, cz, headX, headZ, radius, 1);
        if (strict.status() == Status.FOLLOW) return strict;
        // only if that fails, look across holes of up to two chunks (misread or not yet received)
        Step bridged = follow(map, cx, cz, headX, headZ, radius, 3);
        return bridged.status() == Status.FOLLOW ? bridged : strict;
    }

    private static Step follow(ChunkMap map, int cx, int cz, double headX, double headZ, int radius, int reach) {
        int[] start = nearestOld(map, cx, cz, 4);
        if (start == null) return new Step(Status.LOST, cx, cz, 0, false);

        Set<Long> reached = new HashSet<>();
        List<int[]> cells = new ArrayList<>();
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        queue.add(start);
        reached.add(ChunkMap.key(start[0], start[1]));
        // remembers how each chunk was reached, so we can follow the trail instead of cutting corners
        Map<Long, int[]> parent = new HashMap<>();
        while (!queue.isEmpty()) {
            int[] cell = queue.poll();
            cells.add(cell);
            for (int ox = -reach; ox <= reach; ox++) {
                for (int oz = -reach; oz <= reach; oz++) {
                    int nx = cell[0] + ox, nz = cell[1] + oz;
                    if (Math.abs(nx - cx) <= radius && Math.abs(nz - cz) <= radius && map.isOld(nx, nz)
                        && reached.add(ChunkMap.key(nx, nz))) {
                        queue.add(new int[]{nx, nz});
                        parent.put(ChunkMap.key(nx, nz), cell);
                    }
                }
            }
        }

        Map<Long, int[]> frontier = new HashMap<>();
        List<int[]> frontierOrder = new ArrayList<>();
        int[] furthest = start;
        double furthestAlong = -Double.MAX_VALUE;

        for (int[] c : cells) {
            double dx = c[0] - cx, dz = c[1] - cz;
            double dist = Math.hypot(dx, dz);
            double along = dx * headX + dz * headZ;
            if (along > furthestAlong) {
                furthestAlong = along;
                furthest = c;
            }
            if (dist < 3 || along / dist < FORWARD_COS) continue;
            for (int[] o : FOUR) {
                if (!map.isKnown(c[0] + o[0], c[1] + o[1])) {
                    frontier.put(ChunkMap.key(c[0], c[1]), c);
                    frontierOrder.add(c);
                    break;
                }
            }
        }

        List<List<int[]>> clusters = new ArrayList<>();
        for (int[] seed : frontierOrder) {
            if (frontier.remove(ChunkMap.key(seed[0], seed[1])) == null) continue;
            List<int[]> cluster = new ArrayList<>();
            ArrayDeque<int[]> open = new ArrayDeque<>();
            open.add(seed);
            while (!open.isEmpty()) {
                int[] c = open.poll();
                cluster.add(c);
                for (int ox = -2; ox <= 2; ox++) {
                    for (int oz = -2; oz <= 2; oz++) {
                        int[] next = frontier.remove(ChunkMap.key(c[0] + ox, c[1] + oz));
                        if (next != null) open.add(next);
                    }
                }
            }
            clusters.add(cluster);
        }

        int[] target = null;
        double bestScore = -Double.MAX_VALUE;
        for (List<int[]> cluster : clusters) {
            double mx = 0, mz = 0;
            for (int[] c : cluster) {
                mx += c[0];
                mz += c[1];
            }
            mx /= cluster.size();
            mz /= cluster.size();
            double dx = mx - cx, dz = mz - cz;
            double dist = Math.max(Math.hypot(dx, dz), 1e-6);
            double score = (dx * headX + dz * headZ) / dist * 20 + Math.min(cluster.size(), 8) + dist * 0.2;
            if (score <= bestScore) continue;
            bestScore = score;

            // aim at the member closest to the middle of this opening
            double closest = Double.MAX_VALUE;
            for (int[] c : cluster) {
                double d = Math.hypot(c[0] - mx, c[1] - mz);
                if (d < closest) {
                    closest = d;
                    target = c;
                }
            }
        }

        if (target == null) {
            int[] w = waypoint(map, parent, cx, cz, furthest, reach);
            return new Step(Status.END, w[0], w[1], 0, Math.hypot(furthest[0] - cx, furthest[1] - cz) <= 2);
        }
        int[] w = waypoint(map, parent, cx, cz, target, reach);
        return new Step(Status.FOLLOW, w[0], w[1], clusters.size(), false);
    }

    /** The furthest chunk on the path to the goal that can be flown to in a straight line over old chunks. */
    private static int[] waypoint(ChunkMap map, Map<Long, int[]> parent, int cx, int cz, int[] goal, int reach) {
        List<int[]> path = new ArrayList<>();
        for (int[] c = goal; c != null; c = parent.get(ChunkMap.key(c[0], c[1]))) path.add(c);
        for (int i = 0; i < path.size(); i++) {
            int[] c = path.get(i);
            if (clearLine(map, cx, cz, c[0], c[1], reach > 1 ? 5 : 0)) return c;
        }
        // we have drifted off the trail: head back to its nearest chunk, a little way along
        return path.get(Math.max(0, path.size() - 3));
    }

    private static boolean clearLine(ChunkMap map, int x0, int z0, int x1, int z1, int allowed) {
        int samples = (int) Math.ceil(Math.hypot(x1 - x0, z1 - z0) * 2);
        int missing = 0;
        for (int i = 1; i <= samples; i++) {
            double t = (double) i / samples;
            int x = (int) Math.floor(x0 + 0.5 + (x1 - x0) * t);
            int z = (int) Math.floor(z0 + 0.5 + (z1 - z0) * t);
            missing = map.isOld(x, z) ? 0 : missing + 1;
            if (missing > allowed) return false; // samples are half a chunk apart
        }
        return true;
    }

    /**
     * The nearest group of at least {@code minSize} touching old chunks that has not been flown yet,
     * trail-shaped or not. Null if there is none.
     */
    public static int[] nearestCluster(ChunkMap map, int cx, int cz, int radius, int minSize) {
        Set<Long> seen = new HashSet<>();
        int[] best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = cx + dx, z = cz + dz;
                if (!inside(x, z, cx, cz, radius) || !candidate(map, x, z) || !seen.add(ChunkMap.key(x, z))) continue;
                List<int[]> group = new ArrayList<>();
                ArrayDeque<int[]> queue = new ArrayDeque<>();
                queue.add(new int[]{x, z});
                while (!queue.isEmpty()) {
                    int[] cell = queue.poll();
                    group.add(cell);
                    for (int ox = -1; ox <= 1; ox++) {
                        for (int oz = -1; oz <= 1; oz++) {
                            int nx = cell[0] + ox, nz = cell[1] + oz;
                            if (inside(nx, nz, cx, cz, radius) && candidate(map, nx, nz) && seen.add(ChunkMap.key(nx, nz))) {
                                queue.add(new int[]{nx, nz});
                            }
                        }
                    }
                }
                if (group.size() < minSize) continue;
                for (int[] c : group) {
                    double d = Math.hypot(c[0] - cx, c[1] - cz);
                    if (d < bestDist) {
                        bestDist = d;
                        best = c;
                    }
                }
            }
        }
        return best;
    }

    private static int[] nearestOld(ChunkMap map, int cx, int cz, int radius) {
        int[] best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                double d = Math.hypot(dx, dz);
                if (d < bestDist && map.isOld(cx + dx, cz + dz)) {
                    bestDist = d;
                    best = new int[]{cx + dx, cz + dz};
                }
            }
        }
        return best;
    }
}
