package com.skripted.sentinelcore.calibration;

/**
 * A single player's tightly-bounded false-positive-reduction nudge for one
 * {@link CalibrationKey}. Always combined with (never replacing) the global
 * population multiplier, and clamped much closer to 1.0 than the global one
 * so a single player's behaviour — however long observed — can only ever
 * account for a small correction, never a de-facto check bypass.
 */
final class PlayerBaseline {
    private double multiplier = 1.0D;
    private long lastUpdatedMillis;
    private int lastSampleCount;

    double multiplier() {
        return this.multiplier;
    }

    void update(double multiplier, long now, int sampleCount) {
        this.multiplier = multiplier;
        this.lastUpdatedMillis = now;
        this.lastSampleCount = sampleCount;
    }

    long lastUpdatedMillis() {
        return this.lastUpdatedMillis;
    }

    int lastSampleCount() {
        return this.lastSampleCount;
    }
}
