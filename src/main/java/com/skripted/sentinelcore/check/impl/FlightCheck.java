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
 * Detects sustained unauthorised air movement — players who remain airborne
 * for longer than legitimate jump/fall mechanics permit, or who maintain
 * altitude without descending (hovering).
 *
 * <p>A legitimate airborne player follows a parabolic trajectory: upward
 * velocity from a jump decays to zero at the apex, then accelerates downward
 * due to gravity. Hacks that grant creative-flight-like movement produce
 * near-zero vertical deltas for extended periods or never descend at all.
 * This check tracks consecutive airborne ticks and flags anomalies when the
 * player stays aloft without a valid flight mechanic active.</p>
 *
 * <p>Purely horizontal flight (speed) is handled by
 * {@link MovementEnvelopeCheck}. Vertical ascent anomalies are handled by
 * {@link VerticalMotionCheck}. This check specifically targets sustained
 * altitude maintenance — the "hover" pattern.</p>
 */
public final class FlightCheck extends AbstractEvidenceCheck {

    /** Minimum consecutive airborne ticks before any evidence is produced. */
    private static final int MINIMUM_AIRBORNE_TICKS = 30;

    /** After this many airborne ticks, any player still aloft is suspicious. */
    private static final int MAXIMUM_AIRBORNE_TICKS = 80;

    /**
     * Vertical delta magnitude below which the player is considered to be
     * maintaining altitude (neither rising nor falling meaningfully).
     */
    private static final double HOVER_THRESHOLD = 0.005D;

    /** Minimum hovering ticks before the hover sub-vector triggers evidence. */
    private static final int MINIMUM_HOVER_TICKS = 12;

    /** Evidence scale when hovering is detected. */
    private static final double HOVER_EVIDENCE_SCALE = 2.0D;

    /** Evidence scale when total airtime exceeds the maximum. */
    private static final double AIRTIME_EVIDENCE_SCALE = 3.0D;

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

        // Exempt all server-authoritative flight mechanics
        if (vertical.flying() || vertical.gliding() || vertical.riptiding()
                || vertical.insideVehicle() || vertical.inFluid()) {
            resetSession(playerId);
            return CheckOutcome.pass(id());
        }

        // Exempt levitation and slow falling — these modify vertical motion
        // in ways that would otherwise look like hovering.
        if (hasLevitation(context) || hasSlowFalling(context)) {
            resetSession(playerId);
            return CheckOutcome.pass(id());
        }

        // Exemption window (post-velocity, post-rubberband) — let the player
        // settle before we start tracking airtime.
        if (context.exempt()) {
            resetSession(playerId);
            return CheckOutcome.pass(id());
        }

        // If the player is on ground, reset tracking — a new airborne phase
        // may begin on the next tick.
        if (vertical.onGround()) {
            resetSession(playerId);
            return CheckOutcome.pass(id());
        }

        // Player is airborne — update the session
        FlightSession session = this.sessions.computeIfAbsent(playerId, ignored -> new FlightSession());
        session.airTicks++;

        double absVerticalDelta = Math.abs(vertical.verticalDelta());
        if (absVerticalDelta < HOVER_THRESHOLD) {
            session.hoverTicks++;
        } else if (vertical.verticalDelta() < -0.15D) {
            // Player is descending at a meaningful rate — reset hover counter
            // since they're clearly subject to gravity. This prevents false
            // positives from players who jump, then fall, then hit ground late.
            session.hoverTicks = Math.max(0, session.hoverTicks - 2);
        } else if (vertical.verticalDelta() > 0.0D) {
            // Ascending — not hovering. Could be a jump, velocity, or climb.
            // Don't reset hover but don't increment it either.
        }

        if (session.airTicks < MINIMUM_AIRBORNE_TICKS) {
            return CheckOutcome.pass(id());
        }

        double evidence;
        String detail;

        // Vector 1: Hover detection — player maintains near-constant altitude
        // while airborne for many ticks.
        if (session.hoverTicks >= MINIMUM_HOVER_TICKS
                && (double) session.hoverTicks / session.airTicks > 0.35D) {
            evidence = Math.min(10.0D, ((double) session.hoverTicks / MINIMUM_HOVER_TICKS) * HOVER_EVIDENCE_SCALE);
            detail = String.format("hover=%d/%d ticks delta=%.4f",
                    session.hoverTicks, session.airTicks, vertical.verticalDelta());
            return new CheckOutcome(id(), evidence, true, true, detail);
        }

        // Vector 2: Extreme airtime — player has been airborne far longer than
        // any legitimate jump/fall cycle permits.
        if (session.airTicks >= MAXIMUM_AIRBORNE_TICKS) {
            double excess = (double) (session.airTicks - MAXIMUM_AIRBORNE_TICKS) / MAXIMUM_AIRBORNE_TICKS;
            evidence = Math.min(10.0D, excess * AIRTIME_EVIDENCE_SCALE + 1.0D);
            detail = String.format("airtime=%d ticks hover=%d delta=%.4f",
                    session.airTicks, session.hoverTicks, vertical.verticalDelta());
            return new CheckOutcome(id(), evidence, true, true, detail);
        }

        return CheckOutcome.pass(id());
    }

    private void resetSession(UUID playerId) {
        FlightSession session = this.sessions.get(playerId);
        if (session != null) {
            session.airTicks = 0;
            session.hoverTicks = 0;
        }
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
    }
}