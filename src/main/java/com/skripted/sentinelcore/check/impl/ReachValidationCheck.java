package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects repeated attacks extending beyond a latency-aware target hitbox allowance.
 *
 * <p>Vanilla's net combat reach is 3.0 blocks. {@link ReachSample#allowance()} already folds
 * in ping-based latency compensation (see {@code DetectionListener#onDamage}), but that value
 * is clamped again here against {@link ConfigManager#reachHardCap()} so no amount of reported
 * ping can push the effective allowance past a small, bounded tolerance above vanilla's limit.
 */
public final class ReachValidationCheck extends AbstractEvidenceCheck {
    public ReachValidationCheck(ConfigManager configManager) {
        super("reach", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.MODERATE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof ReachSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof ReachSample reach)) {
            return CheckOutcome.pass(id());
        }

        double learnedAllowance = context.profile().getReachDistances().size() < 20
                ? 0.0D
                : Math.min(0.05D, context.profile().getReachDistances().standardDeviation() * 0.1D);

        // Ping compensation is only ever allowed to widen the window up to the configured
        // hard cap - a high (or spoofed) ping value can never legitimize unbounded reach.
        double cappedAllowance = Math.min(reach.allowance(), this.configManager.reachHardCap());
        double permittedDistance = cappedAllowance + learnedAllowance;

        // Attacks through solid blocks are impossible in vanilla - reduce the effective
        // allowance to 0.5 blocks, leaving no normal melee interaction range.
        double obstructionPenalty = reach.obstructed() ? cappedAllowance - 0.5D : 0.0D;

        if (reach.distance() <= permittedDistance - obstructionPenalty) {
            if (reach.distance() <= reach.allowance() + this.configManager.reachBaselineAdmissionMargin()) {
                context.profile().getReachDistances().add(reach.distance());
            }
            return CheckOutcome.pass(id());
        }

        double rawExcess = reach.distance() - (permittedDistance - obstructionPenalty);
        double evidence = rawExcess * this.configManager.reachEvidenceScale();
        if (reach.obstructed()) {
            evidence *= 3.0D;
        }

        // e.g. "distance=3.42 max=3.15 (ping: 45ms) hitbox_dev=0.10 obstructed=false"
        String detail = String.format(
                "distance=%.2f max=%.2f (ping: %dms) hitbox_dev=%.2f obstructed=%s",
                reach.distance(), permittedDistance, reach.compensatedPingMillis(),
                reach.hitboxDeviation(), reach.obstructed());
        return new CheckOutcome(id(), evidence, true, true, detail);
    }
}
