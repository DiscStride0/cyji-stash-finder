package com.cyji.stashfinder.flight;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/** Picks a safe block to stand on near a given column. */
public final class Landing {
    private static final int MAX_RADIUS = 20;

    private Landing() {}

    /**
     * @param startY height to search downwards from in dimensions with a roof; elsewhere the top of
     *               the world is used
     * @return the position to stand in, or null if nothing safe is loaded nearby
     */
    public static BlockPos find(World world, int x, int z, int startY) {
        int top = world.getDimension().hasCeiling() ? startY : world.getTopYInclusive();
        for (int r = 0; r <= MAX_RADIUS; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    BlockPos spot = column(world, x + dx, z + dz, top);
                    if (spot != null) return spot;
                }
            }
        }
        return null;
    }

    private static BlockPos column(World world, int x, int z, int top) {
        if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) return null;

        BlockPos.Mutable pos = new BlockPos.Mutable(x, top, z);
        boolean sawAir = false;
        for (int y = top; y > world.getBottomY(); y--) {
            pos.set(x, y, z);
            BlockState state = world.getBlockState(pos);
            if (state.isAir()) {
                sawAir = true;
                continue;
            }
            if (!state.getFluidState().isEmpty() || hazard(state)) return null;
            // plants, snow layers and the like: keep looking for the floor below
            if (state.getCollisionShape(world, pos).isEmpty()) continue;
            if (!sawAir) continue; // still inside the roof

            BlockPos stand = pos.up().toImmutable();
            if (!clear(world, stand) || !clear(world, stand.up())) return null;
            // no one-block pillars or cliff edges
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (!floorNear(world, stand.add(ox, 0, oz))) return null;
                }
            }
            return stand;
        }
        return null;
    }

    private static boolean clear(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        return state.getCollisionShape(world, pos).isEmpty() && state.getFluidState().isEmpty() && !hazard(state);
    }

    private static boolean floorNear(World world, BlockPos stand) {
        for (int down = 1; down <= 3; down++) {
            BlockPos pos = stand.down(down);
            BlockState state = world.getBlockState(pos);
            if (!state.getFluidState().isEmpty() || hazard(state)) return false;
            if (!state.getCollisionShape(world, pos).isEmpty()) return true;
        }
        return false;
    }

    private static boolean hazard(BlockState state) {
        return state.isOf(Blocks.FIRE) || state.isOf(Blocks.SOUL_FIRE) || state.isOf(Blocks.MAGMA_BLOCK)
            || state.isOf(Blocks.CACTUS) || state.isOf(Blocks.CAMPFIRE) || state.isOf(Blocks.SOUL_CAMPFIRE)
            || state.isOf(Blocks.SWEET_BERRY_BUSH) || state.isOf(Blocks.POWDER_SNOW) || state.isOf(Blocks.COBWEB)
            || state.isOf(Blocks.WITHER_ROSE) || state.isOf(Blocks.END_PORTAL) || state.isOf(Blocks.NETHER_PORTAL)
            || state.isOf(Blocks.POINTED_DRIPSTONE);
    }
}
