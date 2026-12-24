package com.cyji.stashfinder.stash;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.EnderChestBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.block.entity.SignText;
import net.minecraft.block.enums.ChestType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reads a stash out of the loaded world: counts, signs and the blocks to draw. */
public final class StashScanner {
    private static final int HALF_WIDTH = 28;
    private static final int HALF_HEIGHT = 14;

    private static final Set<net.minecraft.block.Block> TERRAIN = Set.of(
        Blocks.STONE, Blocks.DEEPSLATE, Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.GRANITE, Blocks.DIORITE,
        Blocks.ANDESITE, Blocks.TUFF, Blocks.GRAVEL, Blocks.SAND, Blocks.SANDSTONE, Blocks.NETHERRACK,
        Blocks.BASALT, Blocks.BLACKSTONE, Blocks.END_STONE, Blocks.BEDROCK);

    private StashScanner() {}

    /** Returns null if there is no storage in or next to the given chunks. */
    public static StashData scan(World world, Collection<ChunkPos> stashChunks, Collection<String> onlineNames) {
        Set<ChunkPos> area = new HashSet<>();
        for (ChunkPos c : stashChunks) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) area.add(new ChunkPos(c.x + dx, c.z + dz));
            }
        }

        List<BlockPos> storage = new ArrayList<>();
        List<String> signs = new ArrayList<>();
        int doubles = 0, singles = 0, shulkers = 0, enderChests = 0;

        for (ChunkPos c : area) {
            if (!world.getChunkManager().isChunkLoaded(c.x, c.z)) continue;
            WorldChunk chunk = world.getChunk(c.x, c.z);
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                if (be instanceof SignBlockEntity sign) {
                    addText(signs, sign.getFrontText());
                    addText(signs, sign.getBackText());
                    continue;
                }
                if (be instanceof ChestBlockEntity) { // includes trapped chests
                    BlockState state = world.getBlockState(be.getPos());
                    if (!state.contains(ChestBlock.CHEST_TYPE)) continue;
                    ChestType type = state.get(ChestBlock.CHEST_TYPE);
                    if (type == ChestType.SINGLE) singles++;
                    else if (type == ChestType.LEFT) doubles++; // count each pair once
                } else if (be instanceof ShulkerBoxBlockEntity) shulkers++;
                else if (be instanceof EnderChestBlockEntity) enderChests++;
                else if (!(be instanceof BarrelBlockEntity)) continue;
                storage.add(be.getPos());
            }
        }
        if (storage.isEmpty()) return null;

        // the median is a centre that one stray chest cannot drag away
        BlockPos centre = new BlockPos(
            median(storage.stream().mapToInt(BlockPos::getX).toArray()),
            median(storage.stream().mapToInt(BlockPos::getY).toArray()),
            median(storage.stream().mapToInt(BlockPos::getZ).toArray()));

        String owner = OwnerGuesser.guess(signs, onlineNames);
        return new StashData(centre.getX(), centre.getY(), centre.getZ(),
            world.getRegistryKey().getValue().getPath(),
            doubles, singles, shulkers, enderChests, owner, voxels(world, storage, centre));
    }

    private static int median(int[] values) {
        java.util.Arrays.sort(values);
        return values[values.length / 2];
    }

    private static void addText(List<String> out, SignText text) {
        StringBuilder sb = new StringBuilder();
        for (Text line : text.getMessages(false)) sb.append(line.getString()).append('\n');
        if (!sb.toString().isBlank()) out.add(sb.toString());
    }

    private static List<StashData.Voxel> voxels(World world, List<BlockPos> storage, BlockPos centre) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos p : storage) {
            if (Math.abs(p.getX() - centre.getX()) > HALF_WIDTH || Math.abs(p.getY() - centre.getY()) > HALF_HEIGHT
                || Math.abs(p.getZ() - centre.getZ()) > HALF_WIDTH) continue;
            minX = Math.min(minX, p.getX());
            minY = Math.min(minY, p.getY());
            minZ = Math.min(minZ, p.getZ());
            maxX = Math.max(maxX, p.getX());
            maxY = Math.max(maxY, p.getY());
            maxZ = Math.max(maxZ, p.getZ());
        }

        List<StashData.Voxel> out = new ArrayList<>();
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int x = minX - 4; x <= maxX + 4; x++) {
            for (int y = minY - 2; y <= maxY + 2; y++) {
                for (int z = minZ - 4; z <= maxZ + 4; z++) {
                    pos.set(x, y, z);
                    BlockState state = world.getBlockState(pos);
                    if (state.isAir()) continue;
                    // cut away natural terrain above the floor so buried stashes are visible
                    if (y >= minY && TERRAIN.contains(state.getBlock())) continue;

                    StashData.Kind kind = StashData.Kind.BLOCK;
                    int rgb = state.getMapColor(world, pos).color;
                    BlockEntity be = world.getBlockEntity(pos);
                    if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity) {
                        kind = StashData.Kind.CHEST;
                        rgb = 0xD98E2B;
                    } else if (be instanceof ShulkerBoxBlockEntity) {
                        kind = StashData.Kind.SHULKER;
                        rgb = 0xC45BD6;
                    } else if (be instanceof EnderChestBlockEntity) {
                        kind = StashData.Kind.ENDER_CHEST;
                        rgb = 0x1F8F80;
                    } else if (be instanceof SignBlockEntity) {
                        kind = StashData.Kind.SIGN;
                        rgb = 0xF2F2F2;
                    } else if (rgb == 0) { // glass and other blocks without a map colour
                        if (state.getCollisionShape(world, pos).isEmpty()) continue;
                        kind = StashData.Kind.GLASS;
                        rgb = 0xBFE3F0;
                    }
                    out.add(new StashData.Voxel(x - minX, y - minY, z - minZ, rgb, kind));
                }
            }
        }
        return out;
    }
}
