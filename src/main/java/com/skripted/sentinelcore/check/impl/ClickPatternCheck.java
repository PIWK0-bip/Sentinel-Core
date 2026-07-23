package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.calibration.CalibrationKey;
import com.skripted.sentinelcore.calibration.GlobalCalibrationService;
import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.profile.NumericWindow;

/**
 * Identifies sustained high-rate interaction streams with mechanically low timing variance
 * and sub-millisecond jitter patterns characteristic of automated input.
 *
 * <p>Detection vectors: CPS beyond human bounds, unnaturally low variance, excessive
 * jitter regularity, long-term autocorrelation/periodicity, and distribution
 * anomalies (skewness/kurtosis). Designed to flag both pure autoclickers and
 * humanized timers that still exhibit statistically improbable consistency.</p>
 */
public final class ClickPatternCheck extends AbstractEvidenceCheck {
    private final GlobalCalibrationService calibration;

    public ClickPatternCheck(ConfigManager configManager, GlobalCalibrationService calibration) {
        super("click-pattern", configManager);
        this.calibration = calibration;
    }

    @Override
    public CheckStage stage() {
        return CheckStage.EXPENSIVE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof ClickSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof ClickSample)) {
            return CheckOutcome.pass(id());
        }

        if (!context.profile().hasRecentCombat(sample.timestamp(), 750L)) {
            return CheckOutcome.pass(id());
        }

        NumericWindow intervals = context.profile().getClickIntervals();
        if (intervals.size() < this.configManager.clickMinimumSamples()) {
            return CheckOutcome.pass(id());
        }

        double averageInterval = intervals.average();
        if (averageInterval <= 0.0D) {
            return CheckOutcome.pass(id());
        }

        java.util.UUID playerId = context.player().getUniqueId();
        double maxCps = this.configManager.clickMaximumCps() * this.calibration.multiplier(CalibrationKey.CLICK_MAX_CPS, playerId);
        double minVariance = this.configManager.clickMinimumVariance() * this.calibration.multiplier(CalibrationKey.CLICK_MIN_VARIANCE, playerId);

        double cps = 1000.0D / averageInterval;
        double standardDeviation = intervals.standardDeviation();
        double expectedDeviation = Math.max(minVariance, averageInterval * 0.035D);
        double rateExcess = Math.max(0.0D, (cps - maxCps) / maxCps);
        double regularity = Math.max(0.0D, (expectedDeviation - standardDeviation) / expectedDeviation);
        double jitterRegularity = calculateJitterRegularity(intervals, expectedDeviation);
        double shortTermEvidence = (rateExcess + regularity * (cps >= maxCps ? 1.0D : 0.5D)
                + jitterRegularity * 0.3D) * this.configManager.clickEvidenceScale();

        NumericWindow longTermIntervals = context.profile().getLongTermClickIntervals();
        double longTermEvidence = calculateLongTermEvidence(longTermIntervals, minVariance);
        double evidence = shortTermEvidence + longTermEvidence * this.configManager.clickLongTermEvidenceScale();

        boolean eligibleForCalibration = !context.exempt()
                && (System.currentTimeMillis() - context.profile().getSessionStartMillis()) >= this.configManager.calibrationMinSessionMillis()
                && !context.profile().hasRecentSuspicion(sample.timestamp(), this.configManager.calibrationSuspicionLookbackMillis());
        if (eligibleForCalibration) {
            this.calibration.recordSample(CalibrationKey.CLICK_MAX_CPS, playerId, cps, true);
            this.calibration.recordSample(CalibrationKey.CLICK_MIN_VARIANCE, playerId, standardDeviation, true);
        }

        if (evidence <= 0.0D) {
            return CheckOutcome.pass(id());
        }

        String detail = String.format("cps=%.2f deviation=%.2f regularity=%.2f jitter=%.2f longTerm=%d",
                cps, standardDeviation, regularity, jitterRegularity, longTermIntervals.size());
        return new CheckOutcome(id(), evidence, true, false, detail);
    }

    private double calculateLongTermEvidence(NumericWindow intervals, double minVariance) {
        if (intervals.size() < this.configManager.clickLongTermMinimumSamples()) {
            return 0.0D;
        }

        double standardDeviation = intervals.standardDeviation();
        double expectedDeviation = Math.max(minVariance, intervals.average() * 0.035D);
        double regularity = Math.max(0.0D, (expectedDeviation - standardDeviation) / expectedDeviation);
        double autocorrelation = Math.max(0.0D, intervals.autocorrelation(1));
        double periodicity = intervals.dominantPeriodicity();
        double symmetricDistribution = Math.max(0.0D, 1.0D - Math.min(1.0D, Math.abs(intervals.skewness())));
        double flatDistribution = Math.max(0.0D, Math.min(1.0D, -intervals.excessKurtosis() / 3.0D));
        return regularity * 0.35D + autocorrelation * 0.25D + periodicity * 0.25D
                + symmetricDistribution * flatDistribution * 0.15D;
    }

    /**
     * Measures repeatability in adjacent interval deltas relative to the player's
     * current cadence, avoiding a fixed millisecond threshold across click rates.
     */
    private double calculateJitterRegularity(NumericWindow intervals, double expectedDeviation) {
        if (intervals.size() < 5) {
            return 0.0D;
        }

        int deltaCount = intervals.size() - 1;
        double totalDelta = 0.0D;
        for (int index = 0; index < deltaCount; index++) {
            totalDelta += Math.abs(intervals.get(index + 1) - intervals.get(index));
        }
        double meanDelta = totalDelta / deltaCount;
        double variance = 0.0D;
        for (int index = 0; index < deltaCount; index++) {
            double difference = Math.abs(intervals.get(index + 1) - intervals.get(index)) - meanDelta;
            variance += difference * difference;
        }
        double jitterDeviation = Math.sqrt(variance / deltaCount);
        double expectedJitterDeviation = Math.max(1.0D, expectedDeviation * 0.75D);
        return Math.max(0.0D, Math.min(1.0D, (expectedJitterDeviation - jitterDeviation) / expectedJitterDeviation));
    }
}