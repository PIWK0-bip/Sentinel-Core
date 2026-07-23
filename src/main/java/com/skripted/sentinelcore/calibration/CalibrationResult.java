package com.skripted.sentinelcore.calibration;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable result of a complete active calibration session for one player.
 * Holds per-class movement statistics (mean, standard deviation, P99) that
 * detection checks use as dynamic baselines.
 *
 * <p>Movement classification categories:</p>
 * <ul>
 *   <li><b>ground</b> — normal walking/running on a solid surface</li>
 *   <li><b>slab</b> — stepping onto or over a slab (0.5-block vertical offset)</li>
 *   <li><b>stair</b> — stepping onto or over a stair block</li>
 *   <li><b>water</b> — swimming or moving in water / bubble column</li>
 *   <li><b>lava</b> — moving in lava</li>
 *   <li><b>jump</b> — positive vertical velocity while leaving ground</li>
 *   <li><b>fall</b> — negative vertical velocity while airborne</li>
 *   <li><b>climb</b> — moving on ladders, vines, scaffolding</li>
 *   <li><b>vehicle</b> — riding a boat, minecart, or horse</li>
 *   <li><b>glide</b> — elytra gliding</li>
 * </ul>
 */
public record CalibrationResult(
        long timestamp,
        boolean completed,
        int totalSamples,
        Map<String, MovementClassStats> classStats,
        Map<String, Double> combinedBaselines
) {

    /** Returns the combined baseline for a given key, or {@link Double#NaN}. */
    public double baseline(String key) {
        Double value = this.combinedBaselines.get(key);
        return value != null ? value : Double.NaN;
    }

    /** Convenience: true when at least one movement class has sufficient samples. */
    public boolean hasUsableData() {
        return !this.classStats.isEmpty() && totalSamples > 20;
    }

    /**
     * Serialises this result into a flat config section structure.
     * Keys are grouped as {@code <class>.<stat>} (e.g. {@code ground.mean}, {@code ground.stddev}).
     */
    public Map<String, Object> toConfigMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("timestamp", this.timestamp);
        map.put("completed", this.completed);
        map.put("total-samples", this.totalSamples);
        for (var entry : this.classStats.entrySet()) {
            String prefix = entry.getKey() + ".";
            map.put(prefix + "mean", entry.getValue().mean());
            map.put(prefix + "stddev", entry.getValue().stdDev());
            map.put(prefix + "psamples", entry.getValue().percentile99());
            map.put(prefix + "count", entry.getValue().count());
        }
        for (var entry : this.combinedBaselines.entrySet()) {
            map.put("combined." + entry.getKey(), entry.getValue());
        }
        return map;
    }

    /**
     * Statistics for one movement classification bucket.
     */
    public record MovementClassStats(
            int count,
            double mean,
            double stdDev,
            double percentile99
    ) {}
}