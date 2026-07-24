package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects instantaneous vertical steps larger than vanilla's 0.6-block step height
 * completed in a single update while the player was grounded on both sides of the
 * transition and issued no jump.
 *
 * <p>Vanilla auto-step smooths a rise of up to 0.6 blocks into the same tick the
 * player walks into it. A step hack that raises the client-side step height produces
 * the same single-tick signature but for a full block (1.0) or more. This is
 * distinguished from a jump by requiring the player to already be grounded going into
 * the tick and by requiring no recent server- or client-declared upward velocity.</p>
 */
public final class StepCheck extends AbstractEvidenceCheck {

    private static final double VANILLA_STEP_HEIGHT = 0.6D;

    public StepCheck(ConfigManager configManager) {
        super("step", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.MODERATE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof SurfaceMovementSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof SurfaceMovementSample surface)) {
            return CheckOutcome.pass(id());
        }

        if (!surface.wasOnGroundBefore()
                || !surface.onGround()
                || surface.inFluid()
                || surface.touchingClimbable()
                || context.player().isFlying()
                || context.player().isGliding()
                || context.player().isInsideVehicle()
                || context.exempt()) {
            return CheckOutcome.pass(id());
        }

        double recentVerticalVelocity = context.profile().recentVerticalVelocity(
                surface.timestamp(), this.configManager.movementVelocityWindowMillis());
        if (recentVerticalVelocity > 0.0D) {
            return CheckOutcome.pass(id());
        }

        double tickMultiplier = Math.max(1.0D, Math.min(
                this.configManager.maximumMovementTickMultiplier(),
                surface.elapsedMillis() / 50.0D
        ));
        double maximumStep = this.configManager.stepMaximumHeight() * tickMultiplier;
        if (surface.verticalDelta() <= maximumStep) {
            return CheckOutcome.pass(id());
        }

        double evidence = (surface.verticalDelta() - maximumStep)
                / Math.max(0.05D, maximumStep)
                * this.configManager.stepEvidenceScale();
        String detail = String.format("step=%.3f maximum=%.3f elapsed=%d",
                surface.verticalDelta(), maximumStep, surface.elapsedMillis());
        return new CheckOutcome(id(), Math.min(10.0D, evidence), true, true, detail);
    }
}
