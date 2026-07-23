package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects repeated attacks extending beyond a latency-aware target hitbox allowance.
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
        double permittedDistance = reach.allowance() + learnedAllowance;

        // Attacks through solid blocks are impossible in vanilla — reduce the effective
        // allowance to 0.5 blocks, leaving no normal melee interaction range.
        double obstructionPenalty = reach.obstructed() ? reach.allowance() - 0.5D : 0.0D;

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
        String detail = String.format("distance=%.3f allowance=%.3f obstructed=%s",
                reach.distance(), permittedDistance, reach.obstructed());
        return new CheckOutcome(id(), evidence, true, true, detail);
    }
}