package com.skripted.sentinelcore.calibration.heuristic;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.skripted.sentinelcore.SentinelCorePlugin;
import com.skripted.sentinelcore.profile.NumericWindow;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * Turns raw calibration observations into analyzed, per-player statistics:
 * click-pattern variance, ray-traced reach/hitbox measurements, and
 * movement acceleration curves. One {@link PlayerHeuristics} instance is
 * kept per calibration session; all math runs off the calling thread's
 * ownership (callers are expected to invoke {@link #recordClick},
 * {@link #recordReach} and {@link #recordMovement} from whichever thread
 * already owns that event - typically the main thread for the Bukkit
 * events themselves - while {@link #exportToJson} does its file I/O async).
 */
public final class HeuristicEngine {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final long CLICK_WINDOW_MILLIS = 5_000L;
    private static final long CLICK_BUCKET_MILLIS = 1_000L;

    private final SentinelCorePlugin plugin;
    private final Path calibrationsDirectory;
    private final Map<UUID, PlayerHeuristics> perPlayer = new ConcurrentHashMap<>();

    public HeuristicEngine(SentinelCorePlugin plugin) {
        this.plugin = plugin;
        this.calibrationsDirectory = plugin.getDataFolder().toPath().resolve("calibrations");
    }

    public PlayerHeuristics heuristicsFor(UUID playerId) {
        return this.perPlayer.computeIfAbsent(playerId, id -> new PlayerHeuristics());
    }

    public void discard(UUID playerId) {
        this.perPlayer.remove(playerId);
    }

    // ---- ingestion ----

    public void recordClick(UUID playerId, long timestampMillis) {
        heuristicsFor(playerId).clickTracker.record(timestampMillis);
    }

    /**
     * Records one melee/reach observation from {@link EntityDamageByEntityEvent},
     * ray-tracing the exact attacker-to-target distance and correcting for
     * slab/stair/swimming hitbox offsets rather than trusting raw eye-location
     * Euclidean distance alone.
     */
    public void recordReach(UUID playerId, EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player attacker) || !(event.getEntity() instanceof LivingEntity target)) {
            return;
        }

        Vector eye = attacker.getEyeLocation().toVector();

        // Prefer an actual ray trace against the target's real hitbox for the
        // exact contact distance; fall back to corrected Euclidean distance if
        // the ray trace misses (can legitimately happen with fast-moving mobs).
        RayTraceResult trace = attacker.getWorld().rayTraceEntities(
                attacker.getEyeLocation(),
                attacker.getEyeLocation().getDirection(),
                8.0D,
                0.1D,
                entity -> entity.getUniqueId().equals(target.getUniqueId())
        );

        double distance;
        if (trace != null && trace.getHitPosition() != null) {
            distance = eye.distance(trace.getHitPosition());
        } else {
            distance = eye.distance(target.getLocation().toVector())
                    - hitboxCorrection(attacker, target);
        }

        heuristicsFor(playerId).reachTracker.record(Math.max(0.0D, distance));
    }

    /**
     * Records one movement delta observation and derives delta-X/delta-Z
     * acceleration (the second derivative of position) from the two most
     * recent velocity samples.
     */
    public void recordMovement(UUID playerId, double deltaX, double deltaZ, long timestampMillis) {
        heuristicsFor(playerId).movementTracker.record(deltaX, deltaZ, timestampMillis);
    }

    /**
     * Correction, in blocks, applied to a raw eye-to-feet Euclidean distance
     * to account for known hitbox edge cases: bottom vs. top slabs, stair
     * shapes, and the shrunk hitbox a swimming entity presents.
     */
    private double hitboxCorrection(Player attacker, LivingEntity target) {
        double correction = 0.0D;
        Block below = target.getLocation().getBlock().getRelative(BlockFace.DOWN);

        if (below.getBlockData() instanceof Slab slab) {
            correction += slab.getType() == Slab.Type.TOP ? 0.5D : 0.0D;
        } else if (below.getBlockData() instanceof Stairs stairs) {
            correction += stairs.getHalf() == Bisected.Half.TOP ? 0.5D : 0.0D;
        }

        if (target.isSwimming() || target.isInWater()) {
            // A swimming entity's collision box collapses to roughly 0.6 tall
            // instead of ~1.8, which otherwise reads as "extra" reach.
            correction += 0.6D;
        }

        return correction;
    }

    // ---- serialization ----

    /**
     * Dynamically serializes a player's analyzed heuristics to
     * {@code /calibrations/<uuid>-<timestamp>.json} using non-blocking NIO,
     * off the calling thread.
     */
    public CompletableFuture<Path> exportToJson(UUID playerId, String playerName) {
        PlayerHeuristics heuristics = this.perPlayer.get(playerId);
        if (heuristics == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("No heuristics recorded for " + playerId));
        }

        HeuristicSnapshot snapshot = heuristics.snapshot(playerId, playerName);
        String json = GSON.toJson(snapshot);

        return CompletableFuture.supplyAsync(() -> {
            try {
                Files.createDirectories(this.calibrationsDirectory);
                Path target = this.calibrationsDirectory.resolve(playerId + "-" + System.currentTimeMillis() + ".json");
                Files.writeString(target, json, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                return target;
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }).whenComplete((path, error) -> {
            if (error != null) {
                this.plugin.getLogger().log(Level.WARNING, "Failed to write calibration JSON for " + playerId, error);
            }
        });
    }

    // ---- per-player state ----

    /** All rolling trackers for a single calibration subject. */
    public static final class PlayerHeuristics {
        final ClickPatternTracker clickTracker = new ClickPatternTracker();
        final ReachTracker reachTracker = new ReachTracker();
        final MovementVectorTracker movementTracker = new MovementVectorTracker();

        public HeuristicSnapshot snapshot(UUID playerId, String playerName) {
            return new HeuristicSnapshot(
                    playerId.toString(),
                    playerName,
                    System.currentTimeMillis(),
                    clickTracker.cpsMean(), clickTracker.cpsVariance(), clickTracker.cpsStandardDeviation(),
                    reachTracker.samples.average(), reachTracker.samples.standardDeviation(), reachTracker.maxObserved,
                    movementTracker.accelerationX.average(), movementTracker.accelerationX.standardDeviation(),
                    movementTracker.accelerationZ.average(), movementTracker.accelerationZ.standardDeviation()
            );
        }
    }

    /** 5-second rolling window of clicks-per-second, bucketed into 1-second slices. */
    private static final class ClickPatternTracker {
        private final Deque<Long> recentClicks = new ArrayDeque<>();
        private final NumericWindow cpsBucketWindow = new NumericWindow(300); // ~5 min of 1s buckets

        synchronized void record(long timestampMillis) {
            this.recentClicks.addLast(timestampMillis);
            evict(timestampMillis);
            recomputeBucket(timestampMillis);
        }

        private void evict(long now) {
            while (!this.recentClicks.isEmpty() && now - this.recentClicks.peekFirst() > CLICK_WINDOW_MILLIS) {
                this.recentClicks.pollFirst();
            }
        }

        private void recomputeBucket(long now) {
            long bucketFloor = now - (now % CLICK_BUCKET_MILLIS);
            long count = this.recentClicks.stream().filter(t -> t >= bucketFloor - CLICK_BUCKET_MILLIS).count();
            double instantaneousCps = count / (CLICK_BUCKET_MILLIS / 1000.0D);
            this.cpsBucketWindow.add(instantaneousCps);
        }

        synchronized double cpsMean() {
            return this.cpsBucketWindow.average();
        }

        synchronized double cpsStandardDeviation() {
            return this.cpsBucketWindow.standardDeviation();
        }

        synchronized double cpsVariance() {
            double sd = cpsStandardDeviation();
            return sd * sd;
        }
    }

    /** Reach/hitbox distance samples. */
    private static final class ReachTracker {
        final NumericWindow samples = new NumericWindow(256);
        volatile double maxObserved = 0.0D;

        void record(double distance) {
            this.samples.add(distance);
            if (distance > this.maxObserved) {
                this.maxObserved = distance;
            }
        }
    }

    /** Delta-X / delta-Z acceleration curves derived from consecutive velocity samples. */
    private static final class MovementVectorTracker {
        final NumericWindow accelerationX = new NumericWindow(200);
        final NumericWindow accelerationZ = new NumericWindow(200);

        private Double lastVelocityX;
        private Double lastVelocityZ;
        private Long lastTimestamp;

        synchronized void record(double deltaX, double deltaZ, long timestampMillis) {
            if (this.lastTimestamp != null) {
                double dtSeconds = Math.max(0.001D, (timestampMillis - this.lastTimestamp) / 1000.0D);
                if (this.lastVelocityX != null) {
                    accelerationX.add((deltaX - this.lastVelocityX) / dtSeconds);
                }
                if (this.lastVelocityZ != null) {
                    accelerationZ.add((deltaZ - this.lastVelocityZ) / dtSeconds);
                }
            }
            this.lastVelocityX = deltaX;
            this.lastVelocityZ = deltaZ;
            this.lastTimestamp = timestampMillis;
        }
    }

    /** Flat, human-readable JSON shape written to disk. */
    public record HeuristicSnapshot(
            String playerUuid,
            String playerName,
            long generatedAtMillis,
            double clickCpsMean,
            double clickCpsVariance,
            double clickCpsStandardDeviation,
            double reachMean,
            double reachStandardDeviation,
            double reachMax,
            double accelerationXMean,
            double accelerationXStandardDeviation,
            double accelerationZMean,
            double accelerationZStandardDeviation
    ) {
    }
}
