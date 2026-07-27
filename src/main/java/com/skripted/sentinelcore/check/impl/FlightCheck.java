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
 * Flight module: detects sustained unauthorised air movement via two independent
 * vectors that both feed the same VL buffer (see {@link AbstractEvidenceCheck}).
 *
 * <ol>
 *   <li><b>Hover</b> — the client stays airborne with {@code |ΔY| ≈ 0} for more than
 *   {@link ConfigManager#flightHoverTicks()} consecutive ticks. A legitimate airborne
 *   player is always under gravity: rising decelerates, falling accelerates. Near-zero
 *   delta for several ticks straight, with no ladder/web/water/vehicle underneath, is
 *   not reachable through vanilla physics.</li>
 *   <li><b>MotionY curve mismatch</b> — for an airborne player, vanilla applies
 *   {@code vY(t) = (vY(t-1) - 0.08) * 0.98} every tick (gravity, then drag). If the
 *   observed ΔY departs from that projection by more than
 *   {@link ConfigManager#flightMotionTolerance()} and the player has no active upward
 *   impulse (recent server-issued velocity), the client is overriding its own vertical
 *   physics — the signature of a Fly/GroundSpoof-adjacent hack that fakes a legal-looking
 *   trajectory instead of holding altitude outright.</li>
 * </ol>
 *
 * <p>Every server-authoritative flight mechanic (creative/spectator flight, Elytra glide,
 * Riptide, vehicles, fluid) and every temporary physics-altering effect (Levitation,
 * Slow Falling) is exempted outright. Explosion/knockback recoil, slime block and bed
 * bounces, Wind Charge impulses, and vehicle-exit/teleport discontinuities are exempted
 * via the shared {@code PlayerProfile} vertical-grace window rather than being permanently
 * ignored, so strict scoring resumes automatically once the grace period lapses.</p>
 *
 * <p>Ground-truth ({@code onGround} vs. physical AABB contact) is scored separately by
 * {@link GroundSpoofCheck} — this check only concerns itself with vertical speed.</p>
 */
public final class FlightCheck extends AbstractEvidenceCheck {

    private final Map<UUID, FlightSession> sessions = new ConcurrentHashMap<>();

    public FlightCheck(ConfigManager configManager) {
        super("flight", configManager);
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

        UUID playerId = context.player().getUniqueId();

        // Exempt all server-authoritative flight mechanics.
        if (vertical.flying() || vertical.gliding() || vertical.riptiding()
                || vertical.insideVehicle() || vertical.inFluid()) {
            resetSession(playerId);
            return CheckOutcome.pass(id());
        }

        // Exempt levitation and slow falling - these modify vertical motion in ways
        // that would otherwise look like hovering or a physics-curve mismatch.
        if (hasLevitation(context) || hasSlowFalling(context)) {
            resetSession(playerId);
            return CheckOutcome.pass(id());
        }

        // Grace window: explosion/knockback, slime/bed bounce, Wind Charge, or a recent
        // vehicle-exit/teleport. Suspends strict scoring without discarding airtime
        // tracking outright, so a hover that starts the instant grace lapses is still caught.
        if (context.exempt() || vertical.hasVerticalGrace()) {
            return CheckOutcome.pass(id());
        }

        // On ground - a new airborne phase may begin next tick.
        if (vertical.onGround()) {
            resetSession(playerId);
            return CheckOutcome.pass(id());
        }

        FlightSession session = this.sessions.computeIfAbsent(playerId, ignored -> new FlightSession());
        session.airTicks++;

        CheckOutcome hoverOutcome = evaluateHover(context, vertical, session);
        if (hoverOutcome != null) {
            return hoverOutcome;
        }

        return evaluateMotionCurve(context, vertical, session);
    }

    /**
     * Vector 1 - Hover: {@code onGround = false} for more than the configured number of
     * consecutive ticks while {@code ΔY ≈ 0} and the player isn't on a ladder/web/in water.
     */
    private CheckOutcome evaluateHover(PlayerContext context, VerticalMotionSample vertical, FlightSession session) {
        double absVerticalDelta = Math.abs(vertical.verticalDelta());

        if (vertical.touchingLadderOrWebOrWater()) {
            session.hoverTicks = 0;
            return null;
        }

        if (absVerticalDelta <= this.configManager.flightHoverThreshold()) {
            session.hoverTicks++;
        } else if (vertical.verticalDelta() < -0.15D) {
            // Falling at a meaningful rate - clearly still under gravity. Decay rather
            // than hard-reset so a brief real descent between two hover phases doesn't
            // erase all prior evidence.
            session.hoverTicks = Math.max(0, session.hoverTicks - 2);
        }

        int hoverTickThreshold = this.configManager.flightHoverTicks();
        if (session.hoverTicks < hoverTickThreshold) {
            return null;
        }

        double excessTicks = session.hoverTicks - hoverTickThreshold + 1;
        double evidence = Math.min(10.0D, excessTicks * this.configManager.flightHoverEvidenceScale());
        String detail = String.format("hover=%d/%d airTicks delta=%.4f", session.hoverTicks, session.airTicks, vertical.verticalDelta());
        return new CheckOutcome(id(), evidence, true, true, detail);
    }

    /**
     * Vector 2 - MotionY curve mismatch: compares the observed ΔY against vanilla's
     * {@code vY(t) = (vY(t-1) - 0.08) * 0.98} projection. Any recent server-issued upward
     * velocity (jump assist, launch pad plugins, etc.) is treated as a legitimate impulse
     * and skips this tick rather than flagging a projection the server itself invalidated.
     */
    private CheckOutcome evaluateMotionCurve(PlayerContext context, VerticalMotionSample vertical, FlightSession session) {
        long velocityWindow = this.configManager.movementVelocityWindowMillis();
        double issuedVelocity = context.profile().recentVerticalVelocity(vertical.timestamp(), velocityWindow);
        boolean hasActiveUpImpulse = issuedVelocity > 0.08D;
        if (hasActiveUpImpulse) {
            // Fixed: this return value becomes evaluate()'s own return value (see the final
            // "return evaluateMotionCurve(...)" line above) - unlike evaluateHover()'s null,
            // which is just an internal "check the other vector" signal consumed locally,
            // this null was propagating all the way up to AbstractEvidenceCheck.handle(),
            // which unconditionally calls outcome.evidence() on it -> NullPointerException
            // on effectively every "nothing to report" tick.
            return CheckOutcome.pass(id());
        }

        double expected = (vertical.lastVerticalDelta() - 0.08D) * 0.98D;
        double deviation = Math.abs(vertical.verticalDelta() - expected);
        double tolerance = this.configManager.flightMotionTolerance();
        if (deviation <= tolerance) {
            return CheckOutcome.pass(id());
        }

        session.motionMismatchTicks++;
        if (session.motionMismatchTicks < this.configManager.flightMotionMinimumSamples()) {
            return CheckOutcome.pass(id());
        }

        double evidence = Math.min(10.0D, (deviation - tolerance) / Math.max(0.001D, tolerance)
                * this.configManager.flightMotionEvidenceScale());
        String detail = String.format(
                "expectedDy=%.4f actualDy=%.4f lastDy=%.4f deviation=%.4f mismatchTicks=%d",
                expected, vertical.verticalDelta(), vertical.lastVerticalDelta(), deviation, session.motionMismatchTicks
        );
        return new CheckOutcome(id(), evidence, true, true, detail);
    }

    @Override
    protected double cancelConfidence() {
        return this.configManager.flightCancelConfidence();
    }

    @Override
    protected double cancelViolations() {
        // Rule 4 (VL buffer): a one-time lag-induced micro-jump must not immediately
        // reset the player - only sustained, confirmed inconsistency past this VL
        // threshold triggers a position correction back to the safe ground location.
        return this.configManager.flightCorrectionViolations();
    }

    @Override
    protected double alertConfidence() {
        return this.configManager.flightAlertConfidence();
    }

    @Override
    protected double alertViolations() {
        return this.configManager.flightAlertViolations();
    }

    @Override
    protected int minConsecutiveFlags() {
        return this.configManager.flightMinConsecutiveFlags();
    }

    private void resetSession(UUID playerId) {
        FlightSession session = this.sessions.get(playerId);
        if (session != null) {
            session.airTicks = 0;
            session.hoverTicks = 0;
            session.motionMismatchTicks = 0;
        }
    }

    @Override
    public void removePlayer(UUID playerId) {
        super.removePlayer(playerId);
        this.sessions.remove(playerId);
    }

    private static boolean hasLevitation(PlayerContext context) {
        return context.player().hasPotionEffect(org.bukkit.potion.PotionEffectType.LEVITATION);
    }

    private static boolean hasSlowFalling(PlayerContext context) {
        return context.player().hasPotionEffect(org.bukkit.potion.PotionEffectType.SLOW_FALLING);
    }

    private static final class FlightSession {
        int airTicks;
        int hoverTicks;
        int motionMismatchTicks;
    }
}