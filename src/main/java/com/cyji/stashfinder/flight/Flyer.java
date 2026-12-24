package com.cyji.stashfinder.flight;

import meteordevelopment.meteorclient.mixininterface.IVec3d;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.util.hit.HitResult;

/**
 * Velocity-controlled elytra flight in the style of VolytraFly and Meteor's vanilla elytra fly:
 * no rockets, speed ramps up from a start speed, and resets after a rubberband.
 * The module sets a target; {@link #move} rewrites the movement vector every tick.
 */
public final class Flyer {
    public record Tuning(double startSpeed, double accelStep, double verticalSpeed) {}

    private final MinecraftClient mc = MinecraftClient.getInstance();

    private Vec3d target;
    private double maxSpeed;
    private double speed;
    private boolean landing;
    private boolean faceTravel = true;
    private double climbOffset;
    private int jumpWait;
    private volatile boolean rubberbanded;

    public void reset() {
        target = null;
        speed = 0;
        landing = false;
        climbOffset = 0;
        jumpWait = 0;
        rubberbanded = false;
    }

    /** Cruise towards a point, climbing over anything in the way. */
    public void cruise(Vec3d target, double maxSpeed) {
        this.target = target;
        this.maxSpeed = maxSpeed;
        this.landing = false;
        this.faceTravel = true;
    }

    /** Like cruise, but leaves the camera alone so the player can steer with it. */
    public void cruiseFreeLook(Vec3d target, double maxSpeed) {
        cruise(target, maxSpeed);
        this.faceTravel = false;
    }

    /** Gentle vertical descent onto a point. */
    public void descend(Vec3d target) {
        this.target = target;
        this.maxSpeed = 0.4;
        this.landing = true;
        this.climbOffset = 0;
    }

    public void hover() {
        target = null;
        landing = false;
    }

    /** Called from the network thread when the server moves us back. */
    public void onRubberband() {
        rubberbanded = true;
    }

    public boolean hasElytra() {
        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        return chest.contains(DataComponentTypes.GLIDER) && durability(chest) > 1;
    }

    private static int durability(ItemStack stack) {
        return stack.getMaxDamage() - stack.getDamage();
    }

    /**
     * Swaps in a fresh elytra when the worn one runs low. Returns false if it is low and there is
     * no spare.
     */
    public boolean keepElytraHealthy(int minDurability) {
        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (chest.getItem() == Items.ELYTRA && durability(chest) > minDurability) return true;
        FindItemResult spare = InvUtils.find(s -> s.getItem() == Items.ELYTRA && durability(s) > minDurability);
        if (!spare.found()) return chest.getItem() == Items.ELYTRA && durability(chest) > minDurability;
        InvUtils.move().from(spare.slot()).toArmor(2);
        return true;
    }

    /** Jumps and opens the elytra. Call every tick until it returns true. */
    public boolean takeOff() {
        ClientPlayerEntity player = mc.player;
        if (player.isGliding()) return true;
        if (jumpWait > 0) jumpWait--;

        if (player.isOnGround()) {
            if (jumpWait == 0) {
                player.jump();
                jumpWait = 10;
            }
        } else if (player.getVelocity().y < 0 && player.checkGliding()) {
            player.networkHandler.sendPacket(new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
        }
        return false;
    }

    /** Rewrites this tick's movement. {@code holdHorizontal} freezes us while chunks load. */
    public void move(Vec3d movement, Tuning tuning, boolean holdHorizontal) {
        ClientPlayerEntity player = mc.player;
        if (!player.isGliding()) return;

        if (rubberbanded) {
            rubberbanded = false;
            speed = 0;
        }

        Vec3d pos = player.getEntityPos();
        double vx = 0, vy = 0, vz = 0;

        if (target != null) {
            double dx = target.x - pos.x, dz = target.z - pos.z;
            double dist = Math.hypot(dx, dz);

            if (landing) {
                double height = pos.y - target.y;
                // fast while high up, slow near the ground so there is no impact damage
                vy = -MathHelper.clamp(height * 0.08, 0.12, height > 12 ? 0.8 : 0.35);
                if (dist > 0.05) {
                    double s = Math.min(maxSpeed, dist * 0.3);
                    vx = dx / dist * s;
                    vz = dz / dist * s;
                }
                speed = 0;
            } else {
                if (dist > 0.5 && !holdHorizontal) {
                    speed = speed == 0 ? tuning.startSpeed() : speed + tuning.accelStep();
                    speed = Math.min(speed, Math.min(maxSpeed, Math.max(dist * 0.5, 0.2)));
                    double ux = dx / dist, uz = dz / dist;
                    boolean blocked = updateClimb(player, pos, ux, uz);
                    if (!blocked) {
                        vx = ux * speed;
                        vz = uz * speed;
                    } else {
                        speed = 0;
                    }
                    if (faceTravel) player.setYaw((float) Math.toDegrees(Math.atan2(-ux, uz)));
                } else {
                    speed = 0;
                }
                double wanted = target.y + climbOffset;
                vy = MathHelper.clamp(wanted - pos.y, -tuning.verticalSpeed(), tuning.verticalSpeed());
            }
        }

        // never fly into a chunk the client has not received yet
        if ((vx != 0 || vz != 0) && !mc.world.getChunkManager().isChunkLoaded(
            MathHelper.floor(pos.x + vx * 4) >> 4, MathHelper.floor(pos.z + vz * 4) >> 4)) {
            vx = 0;
            vz = 0;
            speed = 0;
        }

        ((IVec3d) movement).meteor$set(vx, vy, vz);
    }

    /** Looks ahead along our path and raises or lowers the climb offset. True if about to hit. */
    private boolean updateClimb(ClientPlayerEntity player, Vec3d pos, double ux, double uz) {
        double ahead = Math.max(12, speed * 12);
        boolean blockedAhead = blocked(player, pos, ux, uz, ahead, 0);
        if (blockedAhead) {
            if (pos.y < mc.world.getTopYInclusive() + 32) climbOffset = Math.max(climbOffset, pos.y - target.y + 6);
        } else if (climbOffset > 0 && !blocked(player, pos, ux, uz, ahead, -4)) {
            climbOffset = Math.max(0, climbOffset - 0.2);
        }
        return blockedAhead && blocked(player, pos, ux, uz, Math.max(2, speed * 2), 0);
    }

    private boolean blocked(ClientPlayerEntity player, Vec3d pos, double ux, double uz, double distance, double yOffset) {
        for (double h : new double[]{0.1, 1.2}) {
            Vec3d from = pos.add(0, h + yOffset, 0);
            Vec3d to = from.add(ux * distance, 0, uz * distance);
            HitResult hit = mc.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.ANY, player));
            if (hit.getType() == HitResult.Type.BLOCK) return true;
        }
        return false;
    }
}
