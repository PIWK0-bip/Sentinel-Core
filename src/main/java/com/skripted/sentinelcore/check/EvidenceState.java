package com.skripted.sentinelcore.check;

import lombok.Getter;

/**
 * Tracks bounded, time-decaying evidence for a player-check pair.
 */
@Getter
public final class EvidenceState {
    private double violations;
    private double buffer;
    private double confidence;
    private double longTermRisk;
    private long lastUpdatedMillis;
    private long lastFlaggedMillis;
    private long lastReportedMillis;
    private int consecutiveFlags;
    private int suppressedReports;

    public void decay(long now, double violationDecayPerSecond, double bufferDecayPerSecond, double confidenceDecayPerSecond, double longTermRiskDecayPerHour) {
        long effectiveNow = normalizedTimestamp(now);
        if (this.lastUpdatedMillis == 0L) {
            this.lastUpdatedMillis = effectiveNow;
            return;
        }

        long elapsed = Math.max(0L, effectiveNow - this.lastUpdatedMillis);
        double elapsedSeconds = elapsed / 1000.0D;
        this.violations = decayValue(this.violations, elapsedSeconds, violationDecayPerSecond);
        this.buffer = decayValue(this.buffer, elapsedSeconds, bufferDecayPerSecond);
        this.confidence = decayValue(this.confidence, elapsedSeconds, confidenceDecayPerSecond);
        this.longTermRisk = decayValue(this.longTermRisk, elapsedSeconds / 3_600.0D, longTermRiskDecayPerHour);
        this.lastUpdatedMillis = effectiveNow;
    }

    public void flag(double evidence, long now, double maximumBuffer, double maximumViolations, double confidenceGainScale) {
        this.flag(evidence, now, maximumBuffer, maximumViolations, confidenceGainScale, 1_000L);
    }

    public void flag(double evidence, long now, double maximumBuffer, double maximumViolations, double confidenceGainScale, long consecutiveWindowMillis) {
        double normalized = finiteNonNegative(evidence);
        double boundedBuffer = finiteNonNegative(maximumBuffer);
        double boundedViolations = finiteNonNegative(maximumViolations);
        double gainScale = finitePositive(confidenceGainScale, 1.0D);
        long effectiveNow = normalizedTimestamp(now);
        long window = Math.max(1L, consecutiveWindowMillis);
        double confidenceGain = normalized / gainScale;
        this.buffer = Math.min(boundedBuffer, finiteNonNegative(this.buffer) + normalized);
        this.violations = Math.min(boundedViolations, finiteNonNegative(this.violations) + normalized);
        double confidenceTarget = Math.min(1.0D, finiteNonNegative(this.confidence) + confidenceGain);
        this.confidence = finiteNonNegative(this.confidence) * 0.8D + confidenceTarget * 0.2D;
        double riskTarget = Math.min(1.0D, finiteNonNegative(this.longTermRisk) + confidenceGain);
        this.longTermRisk = finiteNonNegative(this.longTermRisk) * 0.9D + riskTarget * 0.1D;
        this.consecutiveFlags = this.lastFlaggedMillis > 0L && effectiveNow - this.lastFlaggedMillis <= window
                ? this.consecutiveFlags + 1 : 1;
        this.lastUpdatedMillis = effectiveNow;
        this.lastFlaggedMillis = effectiveNow;
    }

    public double effectiveConfidence() {
        return Math.max(this.confidence, this.longTermRisk);
    }

    public boolean tryReport(long now, long cooldownMillis) {
        long effectiveNow = normalizedTimestamp(now);
        long cooldown = Math.max(0L, cooldownMillis);
        if (this.lastReportedMillis != 0L && effectiveNow - this.lastReportedMillis < cooldown) {
            this.suppressedReports++;
            return false;
        }
        this.lastReportedMillis = effectiveNow;
        return true;
    }

    public int consumeSuppressedReports() {
        int suppressed = this.suppressedReports;
        this.suppressedReports = 0;
        return suppressed;
    }

    public boolean hasConsecutiveFlags(int minimum) {
        return this.consecutiveFlags >= Math.max(1, minimum);
    }

    public void resetLastUpdated() {
        this.lastUpdatedMillis = System.currentTimeMillis();
    }

    public void setViolations(double violations) {
        this.violations = finiteNonNegative(violations);
    }

    public void reward(double bufferReward, double violationReward, double confidenceReward) {
        this.buffer = Math.max(0.0D, finiteNonNegative(this.buffer) - finiteNonNegative(bufferReward));
        this.violations = Math.max(0.0D, finiteNonNegative(this.violations) - finiteNonNegative(violationReward));
        this.confidence = Math.max(0.0D, finiteNonNegative(this.confidence) - finiteNonNegative(confidenceReward));
        this.consecutiveFlags = 0;
    }

    private static double decayValue(double value, double elapsed, double decayRate) {
        return Math.max(0.0D, finiteNonNegative(value) - finiteNonNegative(elapsed) * finiteNonNegative(decayRate));
    }

    private static double finiteNonNegative(double value) {
        return Double.isFinite(value) && value > 0.0D ? value : 0.0D;
    }

    private static double finitePositive(double value, double fallback) {
        return Double.isFinite(value) && value > 0.0D ? value : fallback;
    }

    private long normalizedTimestamp(long timestamp) {
        if (timestamp <= 0L) {
            return this.lastUpdatedMillis == 0L ? System.currentTimeMillis() : this.lastUpdatedMillis;
        }
        return timestamp;
    }
}