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
 * Detects sustained upward travel while horizontally collided with a wall and not on
 * any legitimate climbing surface (ladder, vine, scaffolding) — the "wall climb"
 * pattern produced by hacks that inject constant positive vertical velocity whenever
 * a horizontal collision is present.
 *
 * <p>Legitimate play produces this combination only transiently: a single jump toward
 * a wall yields at most one or two ascending ticks before gravity wins. This check
 * requires several consecutive qualifying ticks before it produces evidence, which
 * keeps ordinary bumping-into-walls-while-jumping from ever flagging.</p>
 */
public final class SpiderCheck extends AbstractEvidenceCheck {

    /** Consecutive qualifying ticks required before any evidence is produced. */
    private static final int MINIMUM_STREAK = 6;

    /** Vertical delta below which a tick is not considered a genuine climb step. */
    private static final double MINIMUM_CLIMB_DELTA = 0.05D;

    /** Vertical delta a single legitimate jump can sustain against a wall. */
    private static final double SINGLE_JUMP_ASCENT_CEILING = 0.42D;

    private final Map<UUID, Integer> streaks = new ConcurrentHashMap<>();

    public SpiderCheck(ConfigManager configManager) {
        super("spider", configManager);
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

        // Every legitimate way of gaining sustained height against a wall.
        if (!surface.collidedHorizontally()
                || surface.touchingClimbable()
                || surface.inFluid()
                || surface.onGround()
                || context.player().isFlying()
                || context.player().isGliding()
                || context.player().isInsideVehicle()
                || context.player().isRiptiding()
                || hasClimbAssistEffect(context)) {
            this.streaks.remove(playerId);
            return CheckOutcome.pass(id());
        }

        // A recent server-issued velocity (knockback, explosion, elytra pop) can produce
        // a few ascending ticks against a wall; don't let that build a streak.
        double recentVerticalVelocity = context.profile().recentVerticalVelocity(
                surface.timestamp(), this.configManager.movementVelocityWindowMillis());
        if (recentVerticalVelocity > 0.08D || context.exempt()) {
            this.streaks.remove(playerId);
            return CheckOutcome.pass(id());
        }

        if (surface.verticalDelta() < MINIMUM_CLIMB_DELTA) {
            // Not ascending this tick — the streak only survives momentary pauses, not
            // descents, since real climbing hacks hold constant upward velocity.
            if (surface.verticalDelta() < -MINIMUM_CLIMB_DELTA) {
                this.streaks.remove(playerId);
            }
            return CheckOutcome.pass(id());
        }

        int streak = this.streaks.merge(playerId, 1, Integer::sum);
        if (streak < MINIMUM_STREAK) {
            return CheckOutcome.pass(id());
        }

        // Beyond MINIMUM_STREAK consecutive ascending, wall-collided ticks, gravity
        // should have long since capped a legitimate jump's ascent — this is no longer
        // explainable by a single jump against a wall.
        double excess = surface.verticalDelta() > SINGLE_JUMP_ASCENT_CEILING
                ? (surface.verticalDelta() - SINGLE_JUMP_ASCENT_CEILING) / SINGLE_JUMP_ASCENT_CEILING
                : 0.0D;
        double evidence = Math.min(10.0D, (streak - MINIMUM_STREAK + 1) * 0.6D + excess * 2.0D);
        String detail = String.format("streak=%d delta=%.3f collided=true", streak, surface.verticalDelta());
        return new CheckOutcome(id(), evidence, true, true, detail);
    }

    private boolean hasClimbAssistEffect(PlayerContext context) {
        return context.player().hasPotionEffect(org.bukkit.potion.PotionEffectType.LEVITATION)
                || context.player().hasPotionEffect(org.bukkit.potion.PotionEffectType.SLOW_FALLING);
    }

    @Override
    public void removePlayer(UUID playerId) {
        super.removePlayer(playerId);
        this.streaks.remove(playerId);
    }
}
