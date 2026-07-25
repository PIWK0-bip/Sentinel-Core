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
 * Detects rotations that fall outside human kinematic bounds using statistical
 * analysis of yaw/pitch deltas, micro-correction patterns, and GCD consistency.
 *
 * <p>A human player's rotation changes follow a smooth, bounded acceleration
 * profile with natural micro-adjustments. Automated aim (kill-aura, aim-assist)
 * produces either unnaturally smooth trajectories (low variance, high GCD
 * consistency) or perfectly random noise (over-humanization), both of which
 * deviate from the characteristic distribution of legitimate mouse input.</p>
 */
public final class RotationAimCheck extends AbstractEvidenceCheck {
    private final GlobalCalibrationService calibration;

    public RotationAimCheck(ConfigManager configManager, GlobalCalibrationService calibration) {
        super("rotation", configManager);
        this.calibration = calibration;
    }

    @Override
    public CheckStage stage() {
        return CheckStage.MODERATE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof RotationSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof RotationSample rotation)) {
            return CheckOutcome.pass(id());
        }

        if (!context.profile().hasRecentCombat(sample.timestamp(), 750L)) {
            return CheckOutcome.pass(id());
        }

        if (this.configManager.rotationExemptWhileSwimmingOrClimbing()
                && (MovementSimulator.isInLiquid(context.player()) || MovementSimulator.isClimbing(context.player()))) {
            return CheckOutcome.pass(id());
        }

        NumericWindow yawDeltas = context.profile().getRotationYawDeltas();
        NumericWindow pitchDeltas = context.profile().getRotationPitchDeltas();

        // Filter teleport-level rotations (e.g., respawn, spectator)
        float yawDelta = Math.abs(rotation.yawDelta());
        float pitchDelta = Math.abs(rotation.pitchDelta());
        if (yawDelta > 360.0F || pitchDelta > 180.0F) {
            return CheckOutcome.pass(id());
        }

        // Clamp pitch to avoid unrealistic values
        pitchDelta = Math.min(pitchDelta, 90.0F);

        // Discard stationary rotations (no information)
        if (yawDelta < 1.0E-4F && pitchDelta < 1.0E-4F) {
            return CheckOutcome.pass(id());
        }

        yawDeltas.add(yawDelta);
        pitchDeltas.add(pitchDelta);

        int minimumSamples = this.configManager.rotationMinimumSamples();
        if (yawDeltas.size() < minimumSamples || pitchDeltas.size() < minimumSamples) {
            return CheckOutcome.pass(id());
        }

        java.util.UUID playerId = context.player().getUniqueId();
        double maxYawDelta = this.configManager.rotationMaximumYawDelta()
                * this.calibration.multiplier(CalibrationKey.ROTATION_MAX_YAW_DELTA, playerId);
        double maxPitchDelta = this.configManager.rotationMaximumPitchDelta()
                * this.calibration.multiplier(CalibrationKey.ROTATION_MAX_PITCH_DELTA, playerId);
        double minMeanDelta = this.configManager.rotationMinimumMeanDelta();
        double maxQuantizationRatio = this.configManager.rotationMaximumQuantizationRatio();

        double meanYaw = yawDeltas.average();
        double meanPitch = pitchDeltas.average();

        // If the mean is below a trivial threshold, there's insufficient rotation
        // to analyse meaningfully.
        if (meanYaw < minMeanDelta && meanPitch < minMeanDelta) {
            return CheckOutcome.pass(id());
        }

        double evidence = 0.0D;
        double maxDeltaWeight = this.configManager.rotationMaxDeltaWeight();
        double quantizationWeight = this.configManager.rotationQuantizationWeight();
        double expectedStdDevRatio = this.configManager.rotationExpectedStdDevRatio();
        double smoothnessWeight = this.configManager.rotationSmoothnessWeight();
        double overHumanizationThreshold = this.configManager.rotationOverHumanizationThreshold();
        double overHumanizationWeight = this.configManager.rotationOverHumanizationWeight();
        double expectedMicroRatio = this.configManager.rotationMicroCorrectionExpectedRatio();
        double microCorrectionWeight = this.configManager.rotationMicroCorrectionWeight();

        // 1. Maximum delta violation: rotation exceeding instantaneous human limits
        double maxYaw = maxAbs(yawDeltas, maxYawDelta);
        double maxPitch = maxAbs(pitchDeltas, maxPitchDelta);
        if (maxYaw > maxYawDelta || maxPitch > maxPitchDelta) {
            double yawExcess = Math.max(0.0D, (maxYaw - maxYawDelta) / maxYawDelta);
            double pitchExcess = Math.max(0.0D, (maxPitch - maxPitchDelta) / maxPitchDelta);
            evidence += (yawExcess + pitchExcess) * maxDeltaWeight;
        }

        // Feed samples from currently-unsuspicious players into the global
        // calibration service. We sample the observed windowed maxima (the
        // same quantities the check above compares against the threshold),
        // not raw instantaneous deltas, so the population percentile is
        // directly comparable to maxYawDelta/maxPitchDelta.
        boolean eligibleForCalibration = !context.exempt()
                && (System.currentTimeMillis() - context.profile().getSessionStartMillis()) >= this.configManager.calibrationMinSessionMillis()
                && !context.profile().hasRecentSuspicion(sample.timestamp(), this.configManager.calibrationSuspicionLookbackMillis());
        if (eligibleForCalibration) {
            this.calibration.recordSample(CalibrationKey.ROTATION_MAX_YAW_DELTA, playerId, maxYaw, true);
            this.calibration.recordSample(CalibrationKey.ROTATION_MAX_PITCH_DELTA, playerId, maxPitch, true);
        }

        // 2. GCD consistency: automated aim often snaps to exact angles, producing
        //    a highly consistent GCD (greatest common divisor) pattern.
        double gcdYaw = estimateGCD(yawDeltas);
        double gcdPitch = estimateGCD(pitchDeltas);
        if (gcdYaw > 0.001D && gcdPitch > 0.001D) {
            double gcdConsistency = Math.min(1.0D, (gcdYaw / 0.05D) * (gcdPitch / 0.05D));
            double yawQuantized = Math.min(1.0D, yawDeltas.standardDeviation() / Math.max(0.01D, gcdYaw));
            double pitchQuantized = Math.min(1.0D, pitchDeltas.standardDeviation() / Math.max(0.01D, gcdPitch));
            double quantizationRatio = (yawQuantized + pitchQuantized) / 2.0D;
            if (quantizationRatio > maxQuantizationRatio) {
                evidence += (quantizationRatio - maxQuantizationRatio) * quantizationWeight;
            }
        }

        // 3. Statistical smoothness anomaly: both too-smooth (low variance for the
        //    observed mean) and too-random (high kurtosis, suggesting over-humanization)
        double yawStdDev = yawDeltas.standardDeviation();
        double pitchStdDev = pitchDeltas.standardDeviation();
        double expectedStdDevYaw = meanYaw * expectedStdDevRatio;
        double expectedStdDevPitch = meanPitch * expectedStdDevRatio;

        if (yawStdDev < expectedStdDevYaw * 0.5D && pitchStdDev < expectedStdDevPitch * 0.5D
                && meanYaw > minMeanDelta && meanPitch > minMeanDelta) {
            double smoothnessAnomaly = 1.0D - (yawStdDev + pitchStdDev) / (expectedStdDevYaw + expectedStdDevPitch);
            evidence += smoothnessAnomaly * smoothnessWeight;
        }

        // 4. Over-humanization: if variance is too high relative to the mean,
        //    the player may be injecting artificial noise to avoid detection.
        if (yawStdDev > meanYaw * overHumanizationThreshold && meanYaw > minMeanDelta) {
            double overHumanization = Math.min(1.0D, (yawStdDev / meanYaw - overHumanizationThreshold) / 2.0D);
            evidence += overHumanization * overHumanizationWeight;
        }
        if (pitchStdDev > meanPitch * overHumanizationThreshold && meanPitch > minMeanDelta) {
            double overHumanization = Math.min(1.0D, (pitchStdDev / meanPitch - overHumanizationThreshold) / 2.0D);
            evidence += overHumanization * overHumanizationWeight;
        }

        // 5. Micro-correction pattern: humans make small corrective adjustments;
        //    their absence (too few micro-corrections) or perfect periodicity
        //    suggests automation.
        double microCorrectionRatio = microCorrectionRatio(yawDeltas, meanYaw);
        if (microCorrectionRatio < expectedMicroRatio * 0.3D) {
            evidence += (expectedMicroRatio - microCorrectionRatio) * microCorrectionWeight;
        }

        if (evidence <= 0.0D) {
            return CheckOutcome.pass(id());
        }

        double scaledEvidence = evidence * this.configManager.rotationEvidenceScale();
        String detail = String.format(
                "yaw=%.2f pitch=%.2f gcd_y=%.4f gcd_p=%.4f smooth=%.2f micro=%.2f",
                maxYaw, maxPitch, gcdYaw, gcdPitch,
                (yawStdDev + pitchStdDev) / (expectedStdDevYaw + expectedStdDevPitch),
                microCorrectionRatio
        );
        return new CheckOutcome(id(), scaledEvidence, true, false, detail);
    }

    /**
     * Estimates the GCD of the yaw/pitch deltas using a numerical approximation.
     * Automated aim tends to produce angles that are multiples of a small base angle,
     * resulting in a high GCD relative to the standard deviation.
     */
    private static double estimateGCD(NumericWindow deltas) {
        if (deltas.size() < 5) {
            return 0.0D;
        }

        double min = Double.MAX_VALUE;
        for (int i = 0; i < deltas.size(); i++) {
            double value = deltas.get(i);
            if (value > 0.001D) {
                min = Math.min(min, value);
            }
        }
        if (min == Double.MAX_VALUE) {
            return 0.0D;
        }

        // Use the smallest non-zero delta as the initial estimate
        double gcd = min;
        for (int iteration = 0; iteration < 3; iteration++) {
            double remainderSum = 0.0D;
            int count = 0;
            for (int i = 0; i < deltas.size(); i++) {
                double value = deltas.get(i);
                if (value > 0.001D) {
                    remainderSum += value % gcd;
                    count++;
                }
            }
            if (count > 0) {
                double meanRemainder = remainderSum / count;
                gcd = Math.max(0.001D, gcd - meanRemainder * 0.5D);
            }
        }
        return gcd;
    }

    /**
     * Computes the ratio of deltas that are "micro-corrections" — small
     * adjustments below 20% of the mean. Humans produce these naturally;
     * their absence suggests automated linear rotation.
     */
    private static double microCorrectionRatio(NumericWindow deltas, double mean) {
        if (deltas.size() < 3 || mean <= 0.0D) {
            return 0.0D;
        }

        double threshold = mean * 0.2D;
        int count = 0;
        for (int i = 1; i < deltas.size(); i++) {
            if (deltas.get(i) < threshold && deltas.get(i) > 0.001D) {
                count++;
            }
        }
        return (double) count / (deltas.size() - 1);
    }

    /**
     * Returns the maximum value in the window, clamped to a sensible upper bound
     * for the configured maximum delta.
     */
    private static double maxAbs(NumericWindow deltas, double maxAllowed) {
        double max = 0.0D;
        for (int i = 0; i < deltas.size(); i++) {
            max = Math.max(max, deltas.get(i));
        }
        return Math.min(max, maxAllowed * 2.0D);
    }
}