package com.skripted.sentinelcore.calibration;

import java.util.Locale;

/**
 * Identifies a single detection threshold that {@link GlobalCalibrationService} is
 * allowed to nudge via a bounded multiplier.
 *
 * <p>{@code upperBound} tells the service which direction "relaxing" the check
 * means: for an upper-bound threshold (e.g. maximum CPS) legitimate values sit
 * below it and the multiplier is derived from a high population percentile;
 * for a lower-bound threshold (e.g. minimum variance) legitimate values sit
 * above it and the multiplier is derived from a low population percentile.</p>
 *
 * <p>This enum intentionally only covers a handful of well-understood,
 * low-risk thresholds. It is not meant to eventually cover every config value —
 * anything that gates a cancel/kick action directly (e.g. action-confidence)
 * should stay admin-controlled.</p>
 */
public enum CalibrationKey {
    CLICK_MAX_CPS(true, 0.80D, 1.35D),
    CLICK_MIN_VARIANCE(false, 0.70D, 1.30D),
    ROTATION_MAX_YAW_DELTA(true, 0.85D, 1.25D),
    ROTATION_MAX_PITCH_DELTA(true, 0.85D, 1.25D);

    private final boolean upperBound;
    private final double defaultMinMultiplier;
    private final double defaultMaxMultiplier;

    CalibrationKey(boolean upperBound, double defaultMinMultiplier, double defaultMaxMultiplier) {
        this.upperBound = upperBound;
        this.defaultMinMultiplier = defaultMinMultiplier;
        this.defaultMaxMultiplier = defaultMaxMultiplier;
    }

    public boolean isUpperBound() {
        return this.upperBound;
    }

    public double defaultMinMultiplier() {
        return this.defaultMinMultiplier;
    }

    public double defaultMaxMultiplier() {
        return this.defaultMaxMultiplier;
    }

    /**
     * Lowercase, hyphenated identifier used both in config paths and in the
     * persisted overlay/audit output (e.g. {@code click-max-cps}).
     */
    public String id() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
