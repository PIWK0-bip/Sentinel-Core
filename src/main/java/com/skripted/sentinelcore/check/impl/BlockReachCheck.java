package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects block place/break interactions beyond vanilla's ~4.5-block interaction range,
 * measured from the player's eye to the center of the target block.
 */
public final class BlockReachCheck extends AbstractEvidenceCheck {
    public BlockReachCheck(ConfigManager configManager) {
        super("block-reach", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.MODERATE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof BlockReachSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof BlockReachSample reach)) {
            return CheckOutcome.pass(id());
        }

        if (reach.distance() <= reach.allowance()) {
            return CheckOutcome.pass(id());
        }

        double rawExcess = reach.distance() - reach.allowance();
        double evidence = rawExcess * this.configManager.blockReachEvidenceScale();

        String detail = String.format(
                "distance=%.2f max=%.2f (ping: %dms) action=%s",
                reach.distance(), reach.allowance(), reach.compensatedPingMillis(),
                reach.placing() ? "place" : "break");
        return new CheckOutcome(id(), evidence, true, true, detail);
    }
}
