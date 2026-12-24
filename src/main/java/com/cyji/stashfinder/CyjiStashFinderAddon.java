package com.cyji.stashfinder.modules;

import com.cyji.stashfinder.CyjiStashFinderAddon;
import com.cyji.stashfinder.flight.Flyer;
import com.cyji.stashfinder.flight.Landing;
import com.cyji.stashfinder.stash.DiscordReporter;
import com.cyji.stashfinder.stash.IsoRenderer;
import com.cyji.stashfinder.stash.StashData;
import com.cyji.stashfinder.stash.StashScanner;
import com.cyji.stashfinder.survey.SurveyPath;
import com.cyji.stashfinder.trail.ChunkClassifier;
import com.cyji.stashfinder.trail.ChunkMap;
import com.cyji.stashfinder.trail.TrailAnalyzer;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.PlayerMoveEvent;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.ChunkDataEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WVerticalList;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.movement.elytrafly.ElytraFly;
import meteordevelopment.meteorclient.systems.modules.world.StashFinder;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class CyjiStashFinder extends Module {
    public enum Direction { AwayFromSpawn, TowardSpawn, CurrentHeading }
    public enum AfterEnd { StayLanded, KeepSearching }
    public enum SearchMode { Auto, CameraDirection, ChunkByChunk }

    private enum State { OUTWARD, MAPPING, INVESTIGATE, FOLLOW, TO_STASH, APPROACH, DESCEND, REPORT, LANDED }
    private enum Reason { STASH, TRAIL_END, EMERGENCY }

    private static final int STASH_GROUP_CHUNKS = 3;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgFlight = settings.createGroup("Flight");
    private final SettingGroup sgTrail = settings.createGroup("Trails");

    private final Setting<String> webhook = sgGeneral.add(new StringSetting.Builder()
        .name("webhook-url")
        .description("Discord webhook that receives stash reports.")
        .defaultValue("")
        .wide()
        .build());

    private final Setting<Boolean> resumeAfterStash = sgGeneral.add(new BoolSetting.Builder()
        .name("resume-after-stash")
        .description("Take off again and carry on once a stash has been reported.")
        .defaultValue(true)
        .build());

    private final Setting<AfterEnd> afterEnd = sgGeneral.add(new EnumSetting.Builder<AfterEnd>()
        .name("after-trail-end")
        .description("What to do after landing at the end of a trail.")
        .defaultValue(AfterEnd.StayLanded)
        .build());

    private final Setting<Integer> cruiseY = sgFlight.add(new IntSetting.Builder()
        .name("cruise-y")
        .description("Height to search and follow at.")
        .defaultValue(200)
        .range(-64, 2000)
        .sliderRange(64, 320)
        .build());

    private final Setting<Double> startSpeed = sgFlight.add(new DoubleSetting.Builder()
        .name("start-speed")
        .description("Speed in blocks per tick that acceleration starts from.")
        .defaultValue(0.8).min(0.1).sliderMax(2)
        .build());

    private final Setting<Double> acceleration = sgFlight.add(new DoubleSetting.Builder()
        .name("acceleration")
        .description("Speed added every tick.")
        .defaultValue(0.04).min(0.005).sliderMax(0.3)
        .build());

    private final Setting<Double> searchSpeed = sgFlight.add(new DoubleSetting.Builder()
        .name("search-speed")
        .description("Top speed while searching, in blocks per tick.")
        .defaultValue(2.0).min(0.2).sliderMax(5)
        .build());

    private final Setting<Double> followSpeed = sgFlight.add(new DoubleSetting.Builder()
        .name("follow-speed")
        .description("Top speed while following a trail, in blocks per tick.")
        .defaultValue(1.6).min(0.2).sliderMax(4)
        .build());

    private final Setting<Double> verticalSpeed = sgFlight.add(new DoubleSetting.Builder()
        .name("vertical-speed")
        .description("Climb and descent speed while cruising.")
        .defaultValue(0.8).min(0.1).sliderMax(3)
        .build());

    private final Setting<Integer> minDurability = sgFlight.add(new IntSetting.Builder()
        .name("min-elytra-durability")
        .description("Swap elytra below this, or land if there is no spare.")
        .defaultValue(30).range(2, 400).sliderRange(2, 100)
        .build());

    private final Setting<Integer> landHealth = sgFlight.add(new IntSetting.Builder()
        .name("land-at-health")
        .description("Land and turn off at this much health.")
        .defaultValue(10).range(1, 36).sliderRange(1, 20)
        .build());

    private final Setting<SearchMode> searchMode = sgTrail.add(new EnumSetting.Builder<SearchMode>()
        .name("search-mode")
        .description("Auto, fly where you look, or sweep chunk by chunk.")
        .defaultValue(SearchMode.Auto)
        .build());

    private final Setting<Double> cameraSpeed = sgTrail.add(new DoubleSetting.Builder()
        .name("camera-speed")
        .description("CameraDirection mode: speed in blocks per tick.")
        .defaultValue(1.5).min(0.2).sliderMax(5)
        .build());

    private final Setting<Integer> sweepRadius = sgTrail.add(new IntSetting.Builder()
        .name("sweep-radius")
        .description("ChunkByChunk mode: 1 is the tightest sweep, higher is faster.")
        .defaultValue(2).range(1, 8).sliderRange(1, 8)
        .build());

    private final Setting<Integer> minOldChunks = sgTrail.add(new IntSetting.Builder()
        .name("investigate-at")
        .description("How many touching old chunks are worth flying over to look at.")
        .defaultValue(3).range(1, 12).sliderRange(1, 12)
        .build());

    private final Setting<Integer> investigateTime = sgTrail.add(new IntSetting.Builder()
        .name("investigate-seconds")
        .description("How long to look around old chunks for a trail before giving up.")
        .defaultValue(45).range(10, 180).sliderRange(10, 180)
        .build());

    private final Setting<Direction> direction = sgTrail.add(new EnumSetting.Builder<Direction>()
        .name("follow-direction")
        .description("Which way to follow a newly found trail.")
        .defaultValue(Direction.AwayFromSpawn)
        .build());

    private final Setting<Integer> minTrailLength = sgTrail.add(new IntSetting.Builder()
        .name("min-trail-length")
        .description("Shortest run of old chunks, in chunks, that counts as a trail.")
        .defaultValue(8).range(5, 32).sliderRange(5, 24)
        .build());

    private final Setting<Integer> mappingRadius = sgTrail.add(new IntSetting.Builder()
        .name("mapping-radius")
        .description("Mapping mode waits until every chunk this close is loaded. Keep below the server view distance.")
        .defaultValue(4).range(2, 16).sliderRange(2, 12)
        .build());

    private final Setting<Integer> saturatedPercent = sgTrail.add(new IntSetting.Builder()
        .name("surrounded-percent")
        .description("With this share of old chunks around you and no trail, fly away from 0,0.")
        .defaultValue(75).range(40, 100).sliderRange(40, 100)
        .build());

    private final Setting<Boolean> showChunks = sgTrail.add(new BoolSetting.Builder()
        .name("show-chunks")
        .description("Draw old (red) and new (green) chunks, to check detection on your server.")
        .defaultValue(true)
        .build());

    private final Flyer flyer = new Flyer();
    private final ChunkMap map = new ChunkMap();
    private final DiscordReporter discord = new DiscordReporter();
    private ExecutorService worker;

    private State state;
    private State resume;
    private Reason reason;
    private Path folder;
    private String dimension;
    private int ticks, stateTicks, endTicks, lostTicks, mapWaitTicks;
    private double headX, headZ;
    // the spot being looked around, and what to do if nothing turns up
    private ChunkPos anchor, lastTrail;
    private boolean lostTrail, endIfNothing;
    private SurveyPath look;
    private int lookCorner;
    private Vec3d waypoint;
    private BlockPos landingSpot;

    private SurveyPath survey;
    private int surveyX, surveyZ, surveyCorner;

    private final Set<ChunkPos> arrived = new LinkedHashSet<>();
    private final Set<ChunkPos> pending = new LinkedHashSet<>();
    private final Set<ChunkPos> current = new LinkedHashSet<>();
    private final Set<ChunkPos> handled = new HashSet<>();

    public CyjiStashFinder() {
        super(Categories.World, "Cyji-Stash-Finder", "Follows chunk trails by elytra and reports stashes to Discord. Made by cyji.");
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onActivate() {
        if (mc.player == null || mc.world == null) {
            toggle();
            return;
        }
        flyer.reset();
        if (!flyer.hasElytra()) {
            error("Put on an elytra first.");
            toggle();
            return;
        }

        ElytraFly elytraFly = Modules.get().get(ElytraFly.class);
        if (elytraFly.isActive()) {
            elytraFly.toggle();
            warning("Turned off Elytra Fly so the two do not fight.");
        }
        StashFinder stashFinder = Modules.get().get(StashFinder.class);
        if (!stashFinder.isActive()) {
            stashFinder.toggle();
            info("Turned on Stash Finder.");
        }
        if (webhook.get().isBlank()) warning("No webhook URL set: renders are only saved to disk.");

        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "cyji-stash-finder");
            t.setDaemon(true);
            return t;
        });

        dimension = mc.world.getRegistryKey().getValue().getPath();
        folder = MeteorClient.FOLDER.toPath().resolve("cyji-stash-finder").resolve(Utils.getFileWorldName()).resolve(dimension);
        arrived.clear();
        pending.clear();
        current.clear();
        handled.clear();
        loadHistory();

        // chunks that were loaded before we were switched on
        int view = viewDistance() + 2;
        ChunkPos here = mc.player.getChunkPos();
        for (int x = here.x - view; x <= here.x + view; x++) {
            for (int z = here.z - view; z <= here.z + view; z++) {
                if (mc.world.getChunkManager().isChunkLoaded(x, z)) {
                    map.put(x, z, ChunkClassifier.isOld(mc.world.getChunk(x, z)));
                    arrived.add(new ChunkPos(x, z));
                }
            }
        }

        double yaw = Math.toRadians(mc.player.getYaw());
        headX = -Math.sin(yaw);
        headZ = Math.cos(yaw);
        ticks = 0;
        survey = null;
        look = null;
        anchor = null;
        lastTrail = null;
        waypoint = null;
        setState(State.OUTWARD);
        resume = State.OUTWARD;
    }

    @Override
    public void onDeactivate() {
        if (folder != null) saveHistory();
        if (worker != null) worker.shutdown(); // lets an upload in progress finish
        worker = null;
        folder = null;
        flyer.reset();
    }

    // ---------------------------------------------------------------- events

    @EventHandler
    private void onChunkData(ChunkDataEvent event) {
        ChunkPos pos = event.chunk().getPos();
        if (!map.isKnown(pos.x, pos.z)) map.put(pos.x, pos.z, ChunkClassifier.isOld(event.chunk()));
        arrived.add(pos);
    }

    @EventHandler
    private void onPacket(PacketEvent.Receive event) {
        if (event.packet instanceof PlayerPositionLookS2CPacket) flyer.onRubberband();
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        toggle();
    }

    @EventHandler
    private void onMove(PlayerMoveEvent event) {
        if (mc.player == null || mc.world == null || state == State.LANDED || state == State.REPORT && mc.player.isOnGround()) return;
        boolean sweeping = state == State.MAPPING && searchMode.get() != SearchMode.CameraDirection;
        boolean hold = sweeping && !loadedAround(searchMode.get() == SearchMode.ChunkByChunk ? sweepRadius.get() : mappingRadius.get())
            || state == State.INVESTIGATE && !loadedAround(2);
        // if something never loads, creep on rather than hang there forever
        mapWaitTicks = hold ? mapWaitTicks + 1 : 0;
        if (mapWaitTicks > 200) hold = false;
        flyer.move(event.movement, new Flyer.Tuning(startSpeed.get(), acceleration.get(), verticalSpeed.get()), hold);
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (!mc.world.getRegistryKey().getValue().getPath().equals(dimension)) {
            warning("Dimension changed, stopping.");
            toggle();
            return;
        }
        ticks++;
        stateTicks++;
        checkForStashes();
        if (ticks % 1200 == 0) saveHistory();

        boolean flying = state != State.LANDED && state != State.REPORT;
        if (flying && reason != Reason.EMERGENCY) checkSafety();

        // the client can still say it is gliding for a moment after touching down
        if (state == State.DESCEND && mc.player.isOnGround()) {
            onLanded();
            return;
        }
        if (flying && !mc.player.isGliding()) {
            if (!flyer.hasElytra()) {
                error("No usable elytra, stopping.");
                toggle();
                return;
            }
            flyer.takeOff();
            return;
        }

        if (!pending.isEmpty() && (state == State.OUTWARD || state == State.MAPPING || state == State.INVESTIGATE || state == State.FOLLOW
            || state == State.LANDED && reason == Reason.TRAIL_END)) {
            startStashRun();
        }

        switch (state) {
            case OUTWARD, MAPPING -> tickSearch();
            case INVESTIGATE -> tickInvestigate();
            case FOLLOW -> tickFollow();
            case TO_STASH -> tickToStash();
            case APPROACH -> tickApproach();
            case DESCEND -> tickDescend();
            case REPORT -> tickReport();
            case LANDED -> {}
        }
    }

    // ---------------------------------------------------------------- searching and following

    private void tickSearch() {
        ChunkPos here = mc.player.getChunkPos();
        int radius = Math.min(16, viewDistance());
        SearchMode mode = searchMode.get();

        if (ticks % 10 == 0) {
            TrailAnalyzer.Density density = TrailAnalyzer.density(map, here.x, here.z, radius);
            if (density.known() >= 20) {
                TrailAnalyzer.Found found = TrailAnalyzer.find(map, here.x, here.z, radius, minTrailLength.get());
                if (found != null) {
                    startFollowing(found);
                    return;
                }
                boolean surrounded = density.oldFraction() * 100 >= saturatedPercent.get();
                if (!surrounded) {
                    int[] old = TrailAnalyzer.nearestCluster(map, here.x, here.z, 32, minOldChunks.get());
                    if (old != null) {
                        info("Old chunks spotted, going to look.");
                        investigate(new ChunkPos(old[0], old[1]), false, false);
                        return;
                    }
                }
                if (mode == SearchMode.Auto) {
                    if (surrounded) {
                        if (state != State.OUTWARD) {
                            info("Surrounded by old chunks, heading away from 0,0.");
                            setState(State.OUTWARD);
                        }
                    } else if (density.nearbyOld() < 6 && state != State.MAPPING) {
                        info("No old chunks nearby, mapping.");
                        survey = null;
                        setState(State.MAPPING);
                    }
                }
            }
        }

        if (mode == SearchMode.CameraDirection) {
            double yaw = Math.toRadians(mc.player.getYaw());
            headX = -Math.sin(yaw);
            headZ = Math.cos(yaw);
            flyer.cruiseFreeLook(new Vec3d(mc.player.getX() + headX * 128, cruiseY.get(), mc.player.getZ() + headZ * 128),
                cameraSpeed.get());
        } else if (mode == SearchMode.ChunkByChunk) {
            if (state != State.MAPPING) {
                survey = null;
                setState(State.MAPPING);
            }
            tickMapping(sweepRadius.get(), Math.min(searchSpeed.get(), 1.0));
        } else if (state == State.MAPPING) {
            tickMapping(mappingRadius.get(), searchSpeed.get());
        } else {
            double x = mc.player.getX(), z = mc.player.getZ(), distance = Math.hypot(x, z);
            double dx = distance < 64 ? headX : x / distance;
            double dz = distance < 64 ? headZ : z / distance;
            fly(x + dx * 128, z + dz * 128, searchSpeed.get());
        }
    }

    // ---------------------------------------------------------------- looking around old chunks

    private void investigate(ChunkPos at, boolean wasFollowing, boolean atEnd) {
        anchor = at;
        lostTrail = wasFollowing;
        endIfNothing = atEnd;
        look = new SurveyPath(2);
        lookCorner = 1;
        setState(State.INVESTIGATE);
    }

    /** Fly to the old chunks, then circle outwards around them until a way onwards shows. */
    private void tickInvestigate() {
        ChunkPos here = mc.player.getChunkPos();

        if (ticks % 5 == 0) {
            if (lostTrail) {
                // straight on first, then hard left and hard right, never back the way we came
                double[][] tries = {{headX, headZ}, {headZ, -headX}, {-headZ, headX}};
                for (double[] t : tries) {
                    TrailAnalyzer.Step step = TrailAnalyzer.follow(map, here.x, here.z, t[0], t[1], 32);
                    if (step.status() != TrailAnalyzer.Status.FOLLOW) continue;
                    double dx = step.targetX() - anchor.x, dz = step.targetZ() - anchor.z, d = Math.hypot(dx, dz);
                    if (d < 2 || (dx * headX + dz * headZ) / d < -0.3) continue;
                    headX = t[0];
                    headZ = t[1];
                    info("Picked the trail back up.");
                    resumeFollowing();
                    return;
                }
            } else {
                TrailAnalyzer.Found found = TrailAnalyzer.find(map, here.x, here.z, Math.min(16, viewDistance()),
                    Math.min(6, minTrailLength.get()));
                if (found != null) {
                    startFollowing(found);
                    return;
                }
            }
        }

        if (stateTicks > investigateTime.get() * 20) {
            if (endIfNothing) {
                info("End of the trail, landing.");
                map.markFollowed(anchor.x, anchor.z, 16);
                land(anchor.x * 16 + 8, anchor.z * 16 + 8, Reason.TRAIL_END);
            } else {
                // nothing here: forget these chunks so we do not keep coming back
                map.markFollowed(anchor.x, anchor.z, 8);
                warning("No trail there, searching again.");
                survey = null;
                setState(State.OUTWARD);
            }
            return;
        }

        int[] corner = look.corner(lookCorner);
        double x = (anchor.x + corner[0]) * 16 + 8, z = (anchor.z + corner[1]) * 16 + 8;
        if (Math.hypot(x - mc.player.getX(), z - mc.player.getZ()) < 8) lookCorner++;
        // stay within reach of the spot: start the circle again once it gets wide
        if (Math.max(Math.abs(corner[0]), Math.abs(corner[1])) > 8) lookCorner = 1;
        fly(x, z, 1.0);
    }

    private void resumeFollowing() {
        endTicks = 0;
        lostTicks = 0;
        waypoint = null;
        setState(State.FOLLOW);
    }

    /** VolytraFly's mapping spiral: lanes two radii apart, so no chunk is skipped. */
    private void tickMapping(int radius, double speed) {
        if (survey == null || survey.radius() != radius) {
            survey = new SurveyPath(radius);
            surveyX = mc.player.getChunkPos().x;
            surveyZ = mc.player.getChunkPos().z;
            surveyCorner = 1;
        }
        int[] corner = survey.corner(surveyCorner);
        double x = (surveyX + corner[0]) * 16 + 8, z = (surveyZ + corner[1]) * 16 + 8;
        if (Math.hypot(x - mc.player.getX(), z - mc.player.getZ()) < 6) surveyCorner++;
        fly(x, z, speed);
    }

    private void startFollowing(TrailAnalyzer.Found found) {
        double dx = found.dirX(), dz = found.dirZ();
        double sign = switch (direction.get()) {
            case AwayFromSpawn -> dx * found.chunkX() + dz * found.chunkZ();
            case TowardSpawn -> -(dx * found.chunkX() + dz * found.chunkZ());
            case CurrentHeading -> dx * headX + dz * headZ;
        };
        headX = sign < 0 ? -dx : dx;
        headZ = sign < 0 ? -dz : dz;
        lastTrail = null;
        info("Found a chunk trail, following it.");
        resumeFollowing();
    }

    private void tickFollow() {
        ChunkPos here = mc.player.getChunkPos();
        if (ticks % 5 == 0 || waypoint == null) {
            map.markFollowed(here.x, here.z, 4);
            if (map.isOld(here.x, here.z)) lastTrail = here;
            TrailAnalyzer.Step step = TrailAnalyzer.follow(map, here.x, here.z, headX, headZ, 32);
            if (step.status() == TrailAnalyzer.Status.LOST) {
                lostTicks += 5;
                if (lostTicks >= 20) {
                    info("Trail slipped, going back to find it.");
                    investigate(lastTrail != null ? lastTrail : here, true, false);
                    return;
                }
            } else {
                lostTicks = 0;
                waypoint = new Vec3d(step.targetX() * 16 + 8, cruiseY.get(), step.targetZ() * 16 + 8);
                double dx = waypoint.x - mc.player.getX(), dz = waypoint.z - mc.player.getZ();
                double length = Math.hypot(dx, dz);
                if (step.status() == TrailAnalyzer.Status.FOLLOW) {
                    endTicks = 0;
                    if (length > 8) turnTowards(dx / length, dz / length);
                } else {
                    endTicks += 5;
                    // looks like the end: circle it first to make sure
                    if (endTicks >= 40 && step.atEnd() || endTicks >= 400) {
                        info("Checking whether the trail really ends here.");
                        investigate(here, true, true);
                        return;
                    }
                }
            }
        }
        if (waypoint == null) return;
        // slow right down when the next point is close, so chunks have time to arrive
        double ahead = Math.hypot(waypoint.x - mc.player.getX(), waypoint.z - mc.player.getZ());
        fly(waypoint.x, waypoint.z, Math.min(followSpeed.get(), Math.max(0.6, ahead / 64)));
    }

    private void turnTowards(double dx, double dz) {
        double x = headX * 0.6 + dx * 0.4, z = headZ * 0.6 + dz * 0.4, length = Math.hypot(x, z);
        if (length < 1e-6) return;
        headX = x / length;
        headZ = z / length;
    }

    private void fly(double x, double z, double speed) {
        flyer.cruise(new Vec3d(x, cruiseY.get(), z), speed);
    }

    // ---------------------------------------------------------------- stashes and landing

    private void checkForStashes() {
        if (arrived.isEmpty()) return;
        StashFinder stashFinder = Modules.get().get(StashFinder.class);
        if (stashFinder.isActive()) {
            Set<ChunkPos> stashes = new HashSet<>();
            for (StashFinder.Chunk chunk : stashFinder.chunks) stashes.add(chunk.chunkPos);
            for (ChunkPos pos : arrived) {
                if (!stashes.contains(pos) || near(handled, pos)) continue;
                if (near(current, pos)) current.add(pos);
                else if (pending.add(pos)) info("Stash Finder hit at %d, %d.", pos.x * 16 + 8, pos.z * 16 + 8);
            }
        }
        arrived.clear();
    }

    private static boolean near(Set<ChunkPos> set, ChunkPos pos) {
        for (ChunkPos other : set) {
            if (Math.abs(other.x - pos.x) <= STASH_GROUP_CHUNKS && Math.abs(other.z - pos.z) <= STASH_GROUP_CHUNKS) return true;
        }
        return false;
    }

    private void startStashRun() {
        ChunkPos first = pending.iterator().next();
        current.clear();
        current.add(first);
        pending.removeIf(pos -> {
            boolean close = near(Set.of(first), pos);
            if (close) current.add(pos);
            return close;
        });
        resume = state;
        info("Flying to the stash.");
        setState(State.TO_STASH);
    }

    private void tickToStash() {
        ChunkPos stash = current.iterator().next();
        double x = stash.x * 16 + 8, z = stash.z * 16 + 8;
        if (Math.hypot(x - mc.player.getX(), z - mc.player.getZ()) < 32
            && mc.world.getChunkManager().isChunkLoaded(stash.x, stash.z)) {
            land((int) x, (int) z, Reason.STASH);
        } else {
            fly(x, z, searchSpeed.get());
        }
    }

    private void land(int x, int z, Reason why) {
        reason = why;
        landingSpot = Landing.find(mc.world, x, z, mc.player.getBlockY());
        if (landingSpot != null) {
            setState(State.APPROACH);
        } else if (why == Reason.STASH) {
            warning("Nowhere safe to land, reporting from the air.");
            flyer.hover();
            setState(State.REPORT);
        } else {
            // keep going and look again shortly
            warning("Nowhere safe to land here, moving on to find a spot.");
            landingSpot = null;
            setState(State.APPROACH);
        }
    }

    private void tickApproach() {
        if (landingSpot == null) {
            if (stateTicks % 20 == 0) {
                landingSpot = Landing.find(mc.world, mc.player.getBlockX(), mc.player.getBlockZ(), mc.player.getBlockY());
            }
            fly(mc.player.getX() + headX * 64, mc.player.getZ() + headZ * 64, 0.8);
            return;
        }
        double x = landingSpot.getX() + 0.5, z = landingSpot.getZ() + 0.5;
        double distance = Math.hypot(x - mc.player.getX(), z - mc.player.getZ());
        if (distance < 0.8) {
            setState(State.DESCEND);
            flyer.descend(new Vec3d(x, landingSpot.getY(), z));
        } else {
            // stay at our height until overhead: dropping early could put a hill in the way
            double height = Math.max(mc.player.getY(), landingSpot.getY() + 12);
            flyer.cruise(new Vec3d(x, Math.min(height, Math.max(cruiseY.get(), landingSpot.getY() + 12)), z), 1.0);
        }
    }

    private void tickDescend() {
        // if something is in the way (a tree, say), pick again
        if (stateTicks > 20 * 30) {
            warning("Could not touch down, picking another spot.");
            land(mc.player.getBlockX() + 8, mc.player.getBlockZ() + 8, reason);
        }
    }

    private void onLanded() {
        flyer.hover();
        switch (reason) {
            case STASH -> setState(State.REPORT);
            case TRAIL_END -> {
                saveHistory();
                if (afterEnd.get() == AfterEnd.KeepSearching) {
                    reason = null;
                    setState(State.OUTWARD);
                } else {
                    info("Landed at the end of the trail.");
                    setState(State.LANDED);
                }
            }
            case EMERGENCY -> {
                warning("Landed for safety, turning off.");
                toggle();
            }
        }
    }

    private void tickReport() {
        // give block entities and sign text a moment to arrive
        if (stateTicks < 60) return;

        List<String> names = new ArrayList<>();
        for (PlayerListEntry entry : mc.player.networkHandler.getPlayerList()) {
            if (!entry.getProfile().id().equals(mc.player.getUuid())) names.add(entry.getProfile().name());
        }

        StashData stash = StashScanner.scan(mc.world, current, names);
        handled.addAll(current);
        if (stash == null) warning("The storage is gone, nothing to report.");
        else report(stash, List.copyOf(current));
        current.clear();

        boolean stay = resume == State.LANDED || !resumeAfterStash.get();
        reason = resume == State.LANDED ? Reason.TRAIL_END : null;
        if (!stay) {
            waypoint = null;
            setState(resume);
        } else if (mc.player.isOnGround()) {
            setState(State.LANDED);
        } else {
            // we reported from the air: still need to get down
            land(mc.player.getBlockX(), mc.player.getBlockZ(), Reason.TRAIL_END);
        }
    }

    private void report(StashData stash, List<ChunkPos> chunks) {
        String url = webhook.get();
        Path renders = folder.resolve("renders");
        Path reported = folder.resolve("reported.txt");
        worker.execute(() -> {
            try {
                byte[] png = IsoRenderer.render(stash.voxels());
                Files.createDirectories(renders);
                Files.write(renders.resolve(stash.x() + "_" + stash.y() + "_" + stash.z() + ".png"), png);
                if (url.isBlank()) {
                    mc.execute(() -> info("Stash render saved."));
                    return;
                }
                discord.send(url, stash, png);

                StringBuilder lines = new StringBuilder();
                for (ChunkPos c : chunks) lines.append(c.x).append(' ').append(c.z).append('\n');
                Files.writeString(reported, lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                mc.execute(() -> info("Stash sent to Discord."));
            } catch (Exception e) {
                // the webhook URL is a secret, so keep the exception message out of the log
                CyjiStashFinderAddon.LOG.error("Stash report failed: {}", e.getClass().getSimpleName());
                String why = e instanceof IOException ? e.getMessage() : e.getClass().getSimpleName();
                mc.execute(() -> error("Could not send the stash: %s", why));
            }
        });
    }

    private void checkSafety() {
        boolean hurt = mc.player.getHealth() + mc.player.getAbsorptionAmount() <= landHealth.get();
        boolean worn = !flyer.keepElytraHealthy(minDurability.get());
        if (!hurt && !worn) return;
        warning(hurt ? "Health is low, landing." : "Out of elytra durability, landing.");
        land(mc.player.getBlockX(), mc.player.getBlockZ(), Reason.EMERGENCY);
    }

    // ---------------------------------------------------------------- helpers

    private void setState(State next) {
        state = next;
        stateTicks = 0;
    }

    private int viewDistance() {
        return mc.options.getClampedViewDistance();
    }

    private boolean loadedAround(int radius) {
        ChunkPos here = mc.player.getChunkPos();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz <= radius * radius
                    && !mc.world.getChunkManager().isChunkLoaded(here.x + dx, here.z + dz)) return false;
            }
        }
        return true;
    }

    private void loadHistory() {
        try {
            map.load(folder.resolve("chunks.bin"));
            Path reported = folder.resolve("reported.txt");
            if (Files.exists(reported)) {
                for (String line : Files.readAllLines(reported)) {
                    String[] parts = line.trim().split(" ");
                    if (parts.length == 2) handled.add(new ChunkPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1])));
                }
            }
        } catch (IOException | NumberFormatException e) {
            CyjiStashFinderAddon.LOG.warn("Could not read saved history", e);
        }
    }

    private void saveHistory() {
        try {
            map.save(folder.resolve("chunks.bin"));
        } catch (IOException e) {
            CyjiStashFinderAddon.LOG.warn("Could not save chunk history", e);
        }
    }

    @Override
    public String getInfoString() {
        return state == null ? null : state.name().toLowerCase().replace('_', ' ');
    }

    @Override
    public WWidget getWidget(GuiTheme theme) {
        WVerticalList list = theme.verticalList();
        list.add(theme.label("Made by cyji"));
        WButton test = list.add(theme.button("Send test report")).widget();
        test.action = this::sendTestReport;
        return list;
    }

    private void sendTestReport() {
        String url = webhook.get();
        if (url.isBlank()) {
            error("Set webhook-url first.");
            return;
        }
        List<StashData.Voxel> voxels = new ArrayList<>();
        for (int x = 0; x < 7; x++) {
            for (int z = 0; z < 7; z++) voxels.add(new StashData.Voxel(x, 0, z, 0x8A8A8A, StashData.Kind.BLOCK));
        }
        for (int x = 1; x < 6; x++) voxels.add(new StashData.Voxel(x, 1, 1, 0xD98E2B, StashData.Kind.CHEST));
        voxels.add(new StashData.Voxel(1, 1, 4, 0xC45BD6, StashData.Kind.SHULKER));
        voxels.add(new StashData.Voxel(3, 1, 4, 0x1F8F80, StashData.Kind.ENDER_CHEST));
        StashData sample = new StashData(0, 64, 0, "test report", 2, 1, 1, 1, "Unknown", voxels);

        Thread thread = new Thread(() -> {
            try {
                discord.send(url, sample, IsoRenderer.render(sample.voxels()));
                mc.execute(() -> info("Test report sent."));
            } catch (Exception e) {
                String why = e instanceof IOException ? e.getMessage() : e.getClass().getSimpleName();
                mc.execute(() -> error("Test failed: %s", why));
            }
        }, "cyji-stash-finder-test");
        thread.setDaemon(true);
        thread.start();
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!showChunks.get() || mc.player == null) return;
        ChunkPos here = mc.player.getChunkPos();
        Color oldColor = new Color(230, 70, 60, 140), newColor = new Color(70, 200, 90, 70);
        double y = Math.min(mc.player.getY() - 40, 120);
        for (int x = here.x - 12; x <= here.x + 12; x++) {
            for (int z = here.z - 12; z <= here.z + 12; z++) {
                if (!map.isKnown(x, z)) continue;
                Color c = map.isOld(x, z) ? oldColor : newColor;
                event.renderer.box(x * 16 + 1, y, z * 16 + 1, x * 16 + 15, y, z * 16 + 15, c, c, ShapeMode.Lines, 0);
            }
        }
    }
}
