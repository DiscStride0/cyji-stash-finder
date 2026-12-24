package com.cyji.stashfinder.stash;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Draws an isometric picture of the blocks, with storage showing through walls. Pure Java. */
public final class IsoRenderer {
    private static final int MAX_SIZE = 1600;

    private IsoRenderer() {}

    public static byte[] render(List<StashData.Voxel> voxels) throws IOException {
        List<StashData.Voxel> sorted = new ArrayList<>(voxels);
        // painter's order for a camera looking from +x, +y, +z
        sorted.sort(Comparator.<StashData.Voxel>comparingInt(v -> v.x() + v.y() + v.z()).thenComparingInt(StashData.Voxel::y));

        Map<Long, StashData.Kind> filled = new HashMap<>();
        for (StashData.Voxel v : sorted) filled.put(key(v.x(), v.y(), v.z()), v.kind());

        // projected extent at unit scale
        double minU = 0, maxU = 1, minV = 0, maxV = 1;
        boolean first = true;
        for (StashData.Voxel v : sorted) {
            for (int corner = 0; corner < 8; corner++) {
                int x = v.x() + (corner & 1), y = v.y() + (corner >> 1 & 1), z = v.z() + (corner >> 2 & 1);
                double u = (x - z) * 0.866, w = (x + z) * 0.5 - y;
                if (first) {
                    minU = maxU = u;
                    minV = maxV = w;
                    first = false;
                }
                minU = Math.min(minU, u);
                maxU = Math.max(maxU, u);
                minV = Math.min(minV, w);
                maxV = Math.max(maxV, w);
            }
        }
        double scale = Math.min(48, (MAX_SIZE - 40) / Math.max(maxU - minU, maxV - minV));
        int width = Math.max(320, (int) ((maxU - minU) * scale) + 40);
        int height = Math.max(240, (int) ((maxV - minV) * scale) + 40);
        double offX = (width - (maxU - minU) * scale) / 2 - minU * scale;
        double offY = (height - (maxV - minV) * scale) / 2 - minV * scale;

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0x1E2127));
        g.fillRect(0, 0, width, height);

        for (StashData.Voxel v : sorted) draw(g, v, filled, scale, offX, offY, false);
        // second pass: storage and signs shine through whatever is in front of them
        for (StashData.Voxel v : sorted) {
            if (v.kind() != StashData.Kind.BLOCK && v.kind() != StashData.Kind.GLASS) {
                draw(g, v, filled, scale, offX, offY, true);
            }
        }
        g.dispose();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) throw new IOException("no PNG writer");
        return out.toByteArray();
    }

    private static void draw(Graphics2D g, StashData.Voxel v, Map<Long, StashData.Kind> filled,
                             double scale, double offX, double offY, boolean xray) {
        int x = v.x(), y = v.y(), z = v.z();
        int alpha = xray ? 150 : v.kind() == StashData.Kind.GLASS ? 80 : 255;
        // top, +z (left on screen), +x (right on screen)
        int[][][] faces = {
            {{x, y + 1, z}, {x + 1, y + 1, z}, {x + 1, y + 1, z + 1}, {x, y + 1, z + 1}},
            {{x, y + 1, z + 1}, {x + 1, y + 1, z + 1}, {x + 1, y, z + 1}, {x, y, z + 1}},
            {{x + 1, y + 1, z + 1}, {x + 1, y + 1, z}, {x + 1, y, z}, {x + 1, y, z + 1}},
        };
        long[] neighbour = {key(x, y + 1, z), key(x, y, z + 1), key(x + 1, y, z)};
        double[] shade = {1.0, 0.78, 0.6};

        for (int f = 0; f < 3; f++) {
            StashData.Kind next = filled.get(neighbour[f]);
            if (!xray && next != null && next != StashData.Kind.GLASS) continue; // hidden face
            Polygon p = new Polygon();
            for (int[] c : faces[f]) {
                p.addPoint((int) Math.round((c[0] - c[2]) * 0.866 * scale + offX),
                    (int) Math.round(((c[0] + c[2]) * 0.5 - c[1]) * scale + offY));
            }
            Color color = new Color(
                (int) ((v.rgb() >> 16 & 255) * shade[f]),
                (int) ((v.rgb() >> 8 & 255) * shade[f]),
                (int) ((v.rgb() & 255) * shade[f]), alpha);
            g.setColor(color);
            g.fillPolygon(p);
            boolean special = v.kind() != StashData.Kind.BLOCK && v.kind() != StashData.Kind.GLASS;
            g.setColor(special ? new Color(255, 255, 255, xray ? 170 : 220) : new Color(0, 0, 0, 45));
            g.setStroke(new BasicStroke(special ? 1.4f : 1f));
            g.drawPolygon(p);
        }
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21) | (z & 0x1FFFFF);
    }
}
