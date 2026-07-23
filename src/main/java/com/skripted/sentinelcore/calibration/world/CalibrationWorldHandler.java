package com.skripted.sentinelcore.calibration.world;

import com.skripted.sentinelcore.SentinelCorePlugin;
import net.kyori.adventure.util.TriState;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * Owns the full lifecycle of a single-use, freshly generated world used to
 * isolate a player during {@code ActiveCalibrationManager} calibration.
 * Generation is completely standard - the vanilla overworld generator, real
 * terrain, biomes and structures - so calibration happens in an environment
 * that behaves exactly like a normal survival world.
 *
 * <p><b>Honest note on "asynchronous" world generation:</b> Bukkit's public
 * API mutates the server's live world registry inside {@link Bukkit#createWorld}
 * and {@link Bukkit#unloadWorld}, which is only safe on the primary thread.
 * There is no supported way to build a {@link World} object off-thread. What
 * this class actually offloads to async threads &mdash; the parts that really
 * do cost time &mdash; is: pre-flight disk cleanup of any stale folder from a
 * previous crash, waiting for spawn chunks to finish loading, and the full
 * recursive folder deletion during teardown. Because real terrain generation
 * is not free, the main-thread {@code createWorld} hop can cost a noticeable
 * chunk of a tick the first time a session spins up; this is expected and
 * unavoidable when using the standard generator.</p>
 */
public final class CalibrationWorldHandler {

    private static final String WORLD_PREFIX = "sentinel_calibration_";

    /**
     * Fixed, known-good seed for every calibration world. Vanilla spawn placement
     * (which every {@code Environment.NORMAL} world creation runs synchronously,
     * with no way to skip it via the Bukkit API) searches outward from the origin
     * for suitable land, and on a bad random seed that search can expand across
     * hundreds of chunks and block the main thread for tens of seconds - which is
     * exactly what happened when the seed was left random per session. Pinning a
     * seed with fast, reliable land at spawn makes that search effectively instant
     * every time, with no change to how terrain/biomes/structures actually look.
     */
    private static final long CALIBRATION_WORLD_SEED = 8_534_212_190_123L;

    private final SentinelCorePlugin plugin;

    public CalibrationWorldHandler(SentinelCorePlugin plugin) {
        this.plugin = plugin;
    }

    /** Deterministic, collision-free world name for a given calibration session. */
    public String worldNameFor(UUID sessionId) {
        return WORLD_PREFIX + sessionId;
    }

    /**
     * Asynchronously prepares and creates the isolated calibration world using
     * standard vanilla world generation.
     *
     * @param sessionId unique id of the calibration session (used as the world name)
     * @return a future completed with the created {@link World} on the primary thread
     */
    public CompletableFuture<World> createIsolatedWorld(UUID sessionId) {
        String worldName = worldNameFor(sessionId);
        CompletableFuture<World> future = new CompletableFuture<>();

        // Step 1 (async): clean up any stale folder from a prior crash/teardown failure.
        CompletableFuture.runAsync(() -> deleteRecursively(worldFolder(worldName)))
                .whenComplete((ignored, error) -> {
                    if (error != null) {
                        this.plugin.getLogger().log(Level.WARNING,
                                "Pre-flight cleanup failed for calibration world " + worldName, error);
                    }

                    // Step 2 (main thread, required by the Bukkit API): actually register the world.
                    Bukkit.getScheduler().runTask(this.plugin, () -> {
                        try {
                            World world = new WorldCreator(worldName)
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
                            world.setDifficulty(Difficulty.PEACEFUL);
                            world.setPVP(false);
                            world.setSpawnFlags(false, false);
                            world.setTime(6000L);
                            world.setGameRule(org.bukkit.GameRule.DO_DAYLIGHT_CYCLE, false);
                            world.setGameRule(org.bukkit.GameRule.DO_WEATHER_CYCLE, false);
                            world.setGameRule(org.bukkit.GameRule.DO_MOB_SPAWNING, false);
                            world.getWorldBorder().setCenter(0.5D, 0.5D);
                            world.getWorldBorder().setSize(64.0D);

                            future.complete(world);
                        } catch (Exception e) {
                            future.completeExceptionally(e);
                        }
                    });
                });

        return future;
    }

    /**
     * Waits (asynchronously, from the caller's perspective) for the world's
     * spawn chunk to be fully loaded before teleporting a player in.
     * Callers implement the "dynamically scale the check interval down to
     * 15 ticks" behavior around this future by polling at a tighter interval
     * while it is pending &mdash; see {@code ActiveCalibrationManager}.
     */
    public CompletableFuture<Void> awaitSpawnChunkReady(World world) {
        Location spawn = world.getSpawnLocation();
        CompletableFuture<Void> future = new CompletableFuture<>();
        world.getChunkAtAsync(spawn).thenAccept(chunk -> future.complete(null))
                .exceptionally(t -> {
                    future.completeExceptionally(t);
                    return null;
                });
        return future;
    }

    /**
     * Graceful teardown: teleport the player out first (caller's
     * responsibility, done before invoking this), unload the world without
     * saving, then delete its folder from disk entirely using non-blocking
     * NIO I/O off the main thread.
     */
    public CompletableFuture<Void> teardownWorld(UUID sessionId) {
        String worldName = worldNameFor(sessionId);
        World world = Bukkit.getWorld(worldName);
        CompletableFuture<Void> future = new CompletableFuture<>();

        Runnable deleteFromDisk = () -> CompletableFuture.runAsync(() -> deleteRecursively(worldFolder(worldName)))
                .whenComplete((ignored, error) -> {
                    if (error != null) {
                        this.plugin.getLogger().log(Level.WARNING,
                                "Failed to delete calibration world folder " + worldName, error);
                        future.completeExceptionally(error);
                    } else {
                        this.plugin.getLogger().info("Calibration world " + worldName + " deleted from disk.");
                        future.complete(null);
                    }
                });

        if (world == null) {
            // Nothing loaded (e.g. plugin restarted mid-session) - just try to delete the folder.
            deleteFromDisk.run();
            return future;
        }

        // Ensure zero players remain (belt-and-braces; ActiveCalibrationManager already
        // teleports the target out before calling this).
        Bukkit.getScheduler().runTask(this.plugin, () -> {
            for (Player stray : world.getPlayers()) {
                stray.teleport(Bukkit.getWorlds().get(0).getSpawnLocation());
            }
            boolean unloaded = Bukkit.unloadWorld(world, false); // false = do not save chunks
            if (!unloaded) {
                this.plugin.getLogger().warning("Bukkit refused to unload calibration world " + worldName
                        + " (still has entities/players?). Retrying next tick.");
                Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
                    Bukkit.unloadWorld(world, false);
                    deleteFromDisk.run();
                }, 20L);
                return;
            }
            deleteFromDisk.run();
        });

        return future;
    }

    private Path worldFolder(String worldName) {
        return this.plugin.getServer().getWorldContainer().toPath().resolve(worldName);
    }

    /** Recursively deletes a directory tree. Safe to call on a folder that doesn't exist. */
    private void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException | UncheckedIOException e) {
            this.plugin.getLogger().log(Level.WARNING, "Error while deleting " + root, e);
        }
    }
}