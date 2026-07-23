package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects sustained, unexplained upward travel while excluding every
 * server-authoritative mechanic that legitimately changes vertical motion.
 */
public final class VerticalMotionCheck extends AbstractEvidenceCheck {
    private static final double BASE_JUMP_ASCENT = 0.42D;

    public VerticalMotionCheck(ConfigManager configManager) {
        super("vertical-motion", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.MODERATE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof VerticalMotionSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof VerticalMotionSample vertical)) {
            return CheckOutcome.pass(id());
        }

        if (vertical.elapsedMillis() > this.configManager.maximumMovementSampleMillis()
                || vertical.flying()
                || vertical.gliding()
                || vertical.insideVehicle()
                || vertical.inFluid()
                || vertical.riptiding()
                || hasVerticalMotionEffect(context.player())) {
            return CheckOutcome.pass(id());
        }

        long velocityWindow = this.configManager.movementVelocityWindowMillis();
        double issuedVelocity = context.profile().recentVerticalVelocity(vertical.timestamp(), velocityWindow);
        if (issuedVelocity > 0.08D) {
            return CheckOutcome.pass(id());
        }

        double tickMultiplier = Math.max(1.0D, Math.min(
                this.configManager.maximumMovementTickMultiplier(),
                vertical.elapsedMillis() / 50.0D
        ));
        double maximumAscent = Math.max(BASE_JUMP_ASCENT, this.configManager.verticalMaximumAscentPerTick()) * tickMultiplier;
        if (vertical.verticalDelta() <= maximumAscent) {
            return CheckOutcome.pass(id());
        }

        double evidence = (vertical.verticalDelta() - maximumAscent)
                / Math.max(0.01D, maximumAscent)
                * this.configManager.verticalEvidenceScale();
        String detail = String.format(
                "ascent=%.3f maximum=%.3f elapsed=%d ground=%s",
                vertical.verticalDelta(), maximumAscent, vertical.elapsedMillis(), vertical.onGround()
        );
        return new CheckOutcome(id(), evidence, true, true, detail);
    }

    private boolean hasVerticalMotionEffect(org.bukkit.entity.Player player) {
        return player.getActivePotionEffects().stream().anyMatch(effect -> {
            String effectName = effect.getType().getName();
            return "LEVITATION".equals(effectName) || "SLOW_FALLING".equals(effectName);
        });
    }
}
