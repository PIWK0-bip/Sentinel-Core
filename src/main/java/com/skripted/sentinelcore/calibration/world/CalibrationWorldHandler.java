package com.skripted.sentinelcore.calibration.world;

import com.skripted.sentinelcore.SentinelCorePlugin;
import net.kyori.adventure.util.TriState;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Owns a single, persistent, standard-generation calibration world that is
 * created ONCE and reused for every calibration session, instead of
 * generating (and later deleting) a brand-new world per session.
 *
 * <p>This is a deliberate performance choice for low-spec servers: real
 * vanilla world generation is not free, and doing it fresh for every single
 * session - then throwing the result away a minute later - was the actual
 * cost that showed up as watchdog timeouts on cheap hardware. Since
 * calibration subjects are locked in {@code GameMode.ADVENTURE} for the
 * entire session (see {@code ActiveCalibrationManager}), which already
 * prevents block breaking/placing by default, reusing the same world is
 * safe: nothing about it changes between sessions.</p>
 *
 * <p>Concurrent sessions are kept from visually colliding by handing out one
 * of a small number of fixed, widely-spaced "slots" within that one world.
 * The very first time a given slot is used its local chunks are generated
 * (a real, one-time cost); every later claim of that same slot is
 * effectively instant, since the chunks already exist on disk.</p>
 */
public final class CalibrationWorldHandler {

    private static final String WORLD_NAME = "sentinel_calibration_world";

    /**
     * Fixed, known-good seed. Vanilla spawn placement (which every
     * {@code Environment.NORMAL} world creation runs synchronously, with no
     * way to skip it via the Bukkit API) searches outward from the origin for
     * suitable land, and on a bad random seed that search can expand across
     * hundreds of chunks and block the main thread for tens of seconds.
     * Pinning a seed with fast, reliable land at spawn makes that search
     * effectively instant, with no change to how terrain/biomes/structures
     * actually look. This only matters once now, since the world is only
     * ever created a single time.
     */
    private static final long CALIBRATION_WORLD_SEED = 8_534_212_190_123L;

    /** How many calibration sessions can run at once without sharing a slot. */
    private static final int SLOT_COUNT = 4;

    /** Distance in blocks between slots - far enough that players in different slots never see each other. */
    private static final int SLOT_SPACING = 4_000;

    private final SentinelCorePlugin plugin;
    private final Deque<Integer> freeSlots = new ArrayDeque<>();
    private final Map<UUID, Integer> occupiedSlots = new ConcurrentHashMap<>();

    private volatile CompletableFuture<World> worldReady;

    public CalibrationWorldHandler(SentinelCorePlugin plugin) {
        this.plugin = plugin;
        for (int i = 0; i < SLOT_COUNT; i++) {
            this.freeSlots.addLast(i);
        }
    }

    /**
     * Claims a free slot in the shared calibration world and resolves to the
     * per-session spawn {@link Location} once that slot's local chunk has
     * finished loading/generating.
     *
     * @param sessionId unique id of the calibration session
     * @return a future completed with the session's spawn location on the primary thread
     */
    public CompletableFuture<Location> assignCalibrationArea(UUID sessionId) {
        CompletableFuture<Location> result = new CompletableFuture<>();

        getOrCreateWorld().whenComplete((world, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }

            Bukkit.getScheduler().runTask(this.plugin, () -> {
                Integer slot;
                synchronized (this.freeSlots) {
                    slot = this.freeSlots.pollFirst();
                }
                if (slot == null) {
                    result.completeExceptionally(new IllegalStateException(
                            "No free calibration slot available (" + SLOT_COUNT + " in use) - try again shortly."));
                    return;
                }
                this.occupiedSlots.put(sessionId, slot);

                int x = slot * SLOT_SPACING;
                int z = 0;

                world.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> Bukkit.getScheduler().runTask(this.plugin, () -> {
                    int y = world.getHighestBlockYAt(x, z) + 1;
                    result.complete(new Location(world, x + 0.5D, y, z + 0.5D));
                })).exceptionally(t -> {
                    result.completeExceptionally(t);
                    return null;
                });
            });
        });

        return result;
    }

    /** Lazily creates the single persistent calibration world, exactly once, no matter how many callers ask concurrently. */
    private synchronized CompletableFuture<World> getOrCreateWorld() {
        if (this.worldReady != null) {
            return this.worldReady;
        }

        CompletableFuture<World> future = new CompletableFuture<>();
        this.worldReady = future;

        World existing = Bukkit.getWorld(WORLD_NAME);
        if (existing != null) {
            future.complete(existing);
            return future;
        }

        Bukkit.getScheduler().runTask(this.plugin, () -> {
            try {
                World world = new WorldCreator(WORLD_NAME)
                        .type(WorldType.NORMAL)
                        .environment(World.Environment.NORMAL)
                        .seed(CALIBRATION_WORLD_SEED)
                        .generateStructures(true)
                        .keepSpawnLoaded(TriState.FALSE)
                        .createWorld();

                if (world == null) {
                    future.completeExceptionally(new IllegalStateException("createWorld returned null"));
                    return;
                }

                world.setAutoSave(false);
                // Changed from PEACEFUL/no-PvP/frozen-cycle to a standard survival world:
                // the player must get fully normal Survival gameplay while being calibrated.
                world.setDifficulty(Difficulty.NORMAL);
                world.setPVP(true);
                world.setSpawnFlags(true, true);
                world.setGameRule(org.bukkit.GameRule.DO_DAYLIGHT_CYCLE, true);
                world.setGameRule(org.bukkit.GameRule.DO_WEATHER_CYCLE, true);
                world.setGameRule(org.bukkit.GameRule.DO_MOB_SPAWNING, true);

                // Cheap-server friendly: this world never needs to render/simulate far -
                // sessions only ever need the small area right around their slot.
                world.setViewDistance(4);
                world.setSimulationDistance(4);

                this.plugin.getLogger().info("Created persistent calibration world (one-time cost; "
                        + "reused for every future session).");
                future.complete(world);
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });

        return future;
    }

    /**
     * Releases a session's slot back to the pool. The world itself is never
     * unloaded or deleted - only the claim on that slot is freed so a future
     * session can reuse it (instantly, since its chunks already exist on disk).
     */
    public CompletableFuture<Void> releaseCalibrationArea(UUID sessionId) {
        Integer slot = this.occupiedSlots.remove(sessionId);
        if (slot != null) {
            synchronized (this.freeSlots) {
                this.freeSlots.addLast(slot);
            }
        }
        return CompletableFuture.completedFuture(null);
    }
}