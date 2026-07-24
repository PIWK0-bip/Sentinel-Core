package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Detects sustained near-zero vertical motion while submerged in fluid and not
 * swimming or sneaking — the "liquid walk" pattern produced by hacks that treat the
 * fluid surface as a solid collision plane.
 *
 * <p>A legitimate player in water bobs: buoyancy and gravity keep {@code verticalDelta}
 * oscillating tick to tick unless they are actively swimming (which the client reports)
 * or holding still at the surface momentarily. Sustained rigidity across many ticks
 * without the swimming flag is not reachable through normal fluid physics.</p>
 */
public final class JesusCheck extends AbstractEvidenceCheck {

    private static final int MINIMUM_STREAK = 20;
    private static final double STILLNESS_THRESHOLD = 0.01D;

    private final Map<UUID, Integer> streaks = new ConcurrentHashMap<>();

    public JesusCheck(ConfigManager configManager) {
        super("jesus", configManager);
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

        UUID playerId = context.player().getUniqueId();

        if (!surface.inFluid()
                || surface.swimming()
                || surface.touchingClimbable()
                || context.player().isFlying()
                || context.player().isGliding()
                || context.player().isInsideVehicle()
                || context.player().isRiptiding()
                || context.exempt()) {
            this.streaks.remove(playerId);
            return CheckOutcome.pass(id());
        }

        // A boat, lily pad, or block frame directly beneath is a legitimate reason to
        // stand rigidly at a liquid surface without swimming.
        if (surface.onGround()) {
            this.streaks.remove(playerId);
            return CheckOutcome.pass(id());
        }

        double recentVerticalVelocity = context.profile().recentVerticalVelocity(
                surface.timestamp(), this.configManager.movementVelocityWindowMillis());
        if (recentVerticalVelocity != 0.0D) {
            this.streaks.remove(playerId);
            return CheckOutcome.pass(id());
        }

        if (Math.abs(surface.verticalDelta()) > STILLNESS_THRESHOLD) {
            this.streaks.remove(playerId);
            return CheckOutcome.pass(id());
        }

        int streak = this.streaks.merge(playerId, 1, Integer::sum);
        if (streak < MINIMUM_STREAK) {
            return CheckOutcome.pass(id());
        }

        double evidence = Math.min(10.0D, (streak - MINIMUM_STREAK + 1) * 0.35D);
        String detail = String.format("streak=%d delta=%.4f swimming=false", streak, surface.verticalDelta());
        return new CheckOutcome(id(), evidence, true, true, detail);
    }

    @Override
    public void removePlayer(UUID playerId) {
        super.removePlayer(playerId);
        this.streaks.remove(playerId);
    }
}
