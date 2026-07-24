package com.skripted.sentinelcore.calibration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Accumulates movement snapshots for one player during a calibration run,
 * classifies each sample by movement type, and computes per-class statistics
 * once enough data has been collected.
 *
 * <p>Classification rules:</p>
 * <ul>
 *   <li><b>JUMP</b> — vertical velocity > 0.08 and was on ground previous tick</li>
 *   <li><b>FALL</b> — vertical velocity < -0.05 and not on ground (excluding jumps)</li>
 *   <li><b>SLAB_STEP</b> — on ground, vertical delta between 0.49 and 0.51 (0.5-block step)</li>
 *   <li><b>STAIR_STEP</b> — on ground, vertical delta between 0.49 and 0.51, block below contains "stairs"</li>
 *   <li><b>WATER</b> — inWater or swimming flag set</li>
 *   <li><b>LAVA</b> — inLava set</li>
 *   <li><b>CLIMB</b> — climbing flag set</li>
 *   <li><b>VEHICLE</b> — insideVehicle set</li>
 *   <li><b>GLIDE</b> — gliding or riptiding set</li>
 *   <li><b>GROUND</b> — on ground, none of the above special states</li>
 * </ul>
 */
public final class CalibrationSession {

    /** Movement classification labels used as keys in config and result maps. */
    public enum MovementClass {
        GROUND, SLAB, STAIR, WATER, LAVA, JUMP, FALL, CLIMB, VEHICLE, GLIDE;

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static final int MIN_SAMPLES_PER_CLASS = 20;
    private static final int MIN_TOTAL_SAMPLES = 60;
    private static final double JUMP_VERTICAL_THRESHOLD = 0.08D;
    private static final double FALL_VERTICAL_THRESHOLD = -0.05D;
    private static final double SLAB_VERTICAL_WINDOW = 0.015D;
    private static final double SLAB_VERTICAL_TARGET = 0.5D;

    /**
     * Minimum wall-clock collection time before a session may be finalized, regardless
     * of how quickly the sample-count thresholds are satisfied. Calibration baselines
     * derived from only a few seconds of movement (the old behavior, driven purely by
     * {@code MIN_TOTAL_SAMPLES}) do not capture enough behavioral variety — lag spikes,
     * varied terrain, combat, water — and produced thresholds that were too tight for
     * normal play, which is what caused the false-positive "prediction error" flags.
     */
    private static final long MINIMUM_COLLECTION_MILLIS = 60L * 60L * 1000L; // 1 hour

    private final UUID playerId;
    private final long startedAt;
    private final EnumMap<MovementClass, List<Double>> horizontalSamples;
    private final EnumMap<MovementClass, List<Double>> verticalSamples;
    private final EnumMap<MovementClass, List<Double>> accelerationSamples;
    private int totalSamples;
    private MovementSnapshot previous;

    public CalibrationSession(UUID playerId) {
        this.playerId = playerId;
        this.startedAt = System.currentTimeMillis();
        this.horizontalSamples = new EnumMap<>(MovementClass.class);
        this.verticalSamples = new EnumMap<>(MovementClass.class);
        this.accelerationSamples = new EnumMap<>(MovementClass.class);
        for (MovementClass mc : MovementClass.values()) {
            this.horizontalSamples.put(mc, new ArrayList<>());
            this.verticalSamples.put(mc, new ArrayList<>());
            this.accelerationSamples.put(mc, new ArrayList<>());
        }
    }

    public UUID playerId() {
        return this.playerId;
    }

    public long startedAt() {
        return this.startedAt;
    }

    public int totalSamples() {
        return this.totalSamples;
    }

    /**
     * Accepts one movement snapshot and classifies it into the appropriate
     * movement class(es). All snapshots are stored; only those on the main
     * server thread with an elapsed time within a reasonable bound are used.
     */
    public void accept(MovementSnapshot snapshot) {
        this.totalSamples++;
        MovementClass primary = classify(snapshot);

        double hSpeed = snapshot.horizontalSpeedNormalised();
        double vSpeed = snapshot.verticalSpeedNormalised();

        this.horizontalSamples.get(primary).add(hSpeed);
        this.verticalSamples.get(primary).add(vSpeed);

        // Acceleration: delta of horizontal speed from previous snapshot
        if (this.previous != null && snapshot.elapsedMillis() < 500L
                && !snapshot.insideVehicle() && !snapshot.gliding()) {
            double prevSpeed = this.previous.horizontalSpeedNormalised();
            double accel = (hSpeed - prevSpeed) / Math.max(1.0D, snapshot.elapsedMillis() / 50.0D);
            double clamped = Math.max(-10.0D, Math.min(10.0D, accel));
            this.accelerationSamples.get(primary).add(clamped);
        }

        this.previous = snapshot;
    }

    /**
     * Returns {@code true} once a full hour of collection has elapsed AND a minimum
     * number of total and per-class samples have been gathered, so that statistically
     * meaningful baselines can be derived from a representative slice of play.
     */
    public boolean isComplete() {
        if (System.currentTimeMillis() - this.startedAt < MINIMUM_COLLECTION_MILLIS) {
            return false;
        }
        if (this.totalSamples < MIN_TOTAL_SAMPLES) {
            return false;
        }
        int usableClasses = 0;
        for (MovementClass mc : MovementClass.values()) {
            if (this.horizontalSamples.get(mc).size() >= MIN_SAMPLES_PER_CLASS) {
                usableClasses++;
            }
        }
        // At least GROUND + one other class, or 3 classes total
        return this.horizontalSamples.get(MovementClass.GROUND).size() >= MIN_SAMPLES_PER_CLASS
                && usableClasses >= 2;
    }

    /**
     * Computes and returns the calibration result from the collected data.
     * Safe to call even if not yet complete (returns incomplete result).
     */
    public CalibrationResult compute() {
        Map<String, CalibrationResult.MovementClassStats> classStats = new LinkedHashMap<>();
        Map<String, Double> combined = new LinkedHashMap<>();

        // Per-class horizontal statistics
        for (MovementClass mc : MovementClass.values()) {
            List<Double> hSamples = this.horizontalSamples.get(mc);
            if (hSamples.size() < 5) {
                continue;
            }
            double[] arr = toPrimitive(hSamples);
            double mean = mean(arr);
            double stdDev = stdDev(arr, mean);
            double p99 = percentile(arr, 99.0D);
            classStats.put(mc.label(), new CalibrationResult.MovementClassStats(
                    hSamples.size(), mean, stdDev, p99
            ));
        }

        // Combined baselines: key -> recommended threshold value
        double groundMean = safeMean(this.horizontalSamples.get(MovementClass.GROUND));
        double groundP99 = safePercentile(this.horizontalSamples.get(MovementClass.GROUND), 99.0D);
        combined.put("ground-horizontal-mean", groundMean);
        combined.put("ground-horizontal-p99", groundP99);
        combined.put("ground-horizontal-recommended", groundP99 * 1.15D); // 15% headroom

        double slabMean = safeMean(this.horizontalSamples.get(MovementClass.SLAB));
        if (Double.isFinite(slabMean)) {
            combined.put("slab-horizontal-mean", slabMean);
            combined.put("slab-horizontal-recommended", Math.max(groundP99, slabMean) * 1.15D);
        }

        double stairMean = safeMean(this.horizontalSamples.get(MovementClass.STAIR));
        if (Double.isFinite(stairMean)) {
            combined.put("stair-horizontal-mean", stairMean);
            combined.put("stair-horizontal-recommended", Math.max(groundP99, stairMean) * 1.15D);
        }

        double waterMean = safeMean(this.horizontalSamples.get(MovementClass.WATER));
        if (Double.isFinite(waterMean)) {
            combined.put("water-horizontal-mean", waterMean);
            combined.put("water-horizontal-recommended", waterMean * 1.25D);
        }

        double jumpVerticalMax = safeMax(this.verticalSamples.get(MovementClass.JUMP));
        if (Double.isFinite(jumpVerticalMax)) {
            combined.put("jump-vertical-max", jumpVerticalMax);
            combined.put("jump-vertical-recommended", jumpVerticalMax * 1.20D);
        }

        double fallVerticalMax = safeMaxAbs(this.verticalSamples.get(MovementClass.FALL));
        if (Double.isFinite(fallVerticalMax)) {
            combined.put("fall-vertical-max", fallVerticalMax);
            combined.put("fall-vertical-recommended", fallVerticalMax * 1.20D);
        }

        // Vertical velocity from all non-fluid, non-airborne classes
        double verticalMean = safeMean(this.verticalSamples.get(MovementClass.GROUND));
        if (Double.isFinite(verticalMean)) {
            combined.put("vertical-noise-mean", verticalMean);
            combined.put("vertical-noise-stddev",
                    safeStdDev(this.verticalSamples.get(MovementClass.GROUND), verticalMean));
        }

        // Acceleration thresholds
        double accelP99 = safePercentileAllClasses(MovementClass.GROUND, 99.0D);
        if (Double.isFinite(accelP99)) {
            combined.put("acceleration-p99", accelP99);
            combined.put("acceleration-recommended", accelP99 * 1.25D);
        }

        return new CalibrationResult(
                System.currentTimeMillis(),
                isComplete(),
                this.totalSamples,
                classStats,
                combined
        );
    }

    // ---- classification ----

    private MovementClass classify(MovementSnapshot s) {
        // Priority: explicit overrides first
        if (s.riptiding() || s.gliding()) return MovementClass.GLIDE;
        if (s.insideVehicle()) return MovementClass.VEHICLE;
        if (s.climbing()) return MovementClass.CLIMB;
        if (s.inLava()) return MovementClass.LAVA;
        if (s.inWater() || s.swimming()) return MovementClass.WATER;

        // Stair / slab detection: 0.5-block vertical offset while on ground
        if (s.onGround() && Math.abs(s.verticalVelocity() - SLAB_VERTICAL_TARGET) < SLAB_VERTICAL_WINDOW) {
            if (s.onStairs()) return MovementClass.STAIR;
            if (s.onSlab()) return MovementClass.SLAB;
            // Could be either — prefer SLAB as the more common case
            return MovementClass.SLAB;
        }

        // Jump detection: positive velocity after being on ground
        if (s.jumping()) return MovementClass.JUMP;
        if (s.verticalVelocity() > JUMP_VERTICAL_THRESHOLD && s.onGroundPrevious() && !s.onGround()) {
            return MovementClass.JUMP;
        }

        // Fall detection: negative velocity while airborne
        if (s.falling() || (s.verticalVelocity() < FALL_VERTICAL_THRESHOLD && !s.onGround())) {
            return MovementClass.FALL;
        }

        // Default: normal ground movement
        return MovementClass.GROUND;
    }

    // ---- statistics ----

    private static double[] toPrimitive(List<Double> list) {
        double[] result = new double[list.size()];
        for (int i = 0; i < list.size(); i++) {
            result[i] = list.get(i);
        }
        return result;
    }

    private static double mean(double[] values) {
        if (values.length == 0) return Double.NaN;
        double sum = 0.0D;
        for (double v : values) sum += v;
        return sum / values.length;
    }

    private static double stdDev(double[] values, double mean) {
        if (values.length < 2) return 0.0D;
        double sumSq = 0.0D;
        for (double v : values) {
            double diff = v - mean;
            sumSq += diff * diff;
        }
        return Math.sqrt(sumSq / (values.length - 1));
    }

    private static double percentile(double[] values, double p) {
        if (values.length == 0) return Double.NaN;
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double bounded = Math.max(0.0D, Math.min(100.0D, p));
        int rank = (int) Math.ceil(bounded / 100.0D * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, rank))];
    }

    private static double safeMean(List<Double> list) {
        if (list == null || list.isEmpty()) return Double.NaN;
        return mean(toPrimitive(list));
    }

    private static double safePercentile(List<Double> list, double p) {
        if (list == null || list.size() < 3) return Double.NaN;
        return percentile(toPrimitive(list), p);
    }

    private static double safeStdDev(List<Double> list, double mean) {
        if (list == null || list.size() < 3) return 0.0D;
        return stdDev(toPrimitive(list), mean);
    }

    private static double safeMax(List<Double> list) {
        if (list == null || list.isEmpty()) return Double.NaN;
        double max = Double.NEGATIVE_INFINITY;
        for (double v : list) {
            if (v > max) max = v;
        }
        return max;
    }

    private static double safeMaxAbs(List<Double> list) {
        if (list == null || list.isEmpty()) return Double.NaN;
        double max = 0.0D;
        for (double v : list) {
            double abs = Math.abs(v);
            if (abs > max) max = abs;
        }
        return max;
    }

    private double safePercentileAllClasses(MovementClass primary, double p) {
        List<Double> accel = this.accelerationSamples.get(primary);
        if (accel == null || accel.size() < 10) return Double.NaN;
        double[] arr = toPrimitive(accel);
        // Use absolute acceleration for magnitude
        for (int i = 0; i < arr.length; i++) {
            arr[i] = Math.abs(arr[i]);
        }
        return percentile(arr, p);
    }
}