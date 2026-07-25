package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects a client reducing or fully canceling the recoil the server applied
 * after a melee hit ("Anti-Knockback" / "NoKnockback").
 *
 * <p>Every {@link KnockbackSample} handed to this check has already been through
 * {@link com.skripted.sentinelcore.knockback.KnockbackTracker}'s synchronization
 * and safety-filter pipeline (wall/ceiling collision, liquid, climbing, vehicle,
 * conflicting damage, high ping/jitter) — this check's only job is the
 * expected-vs-realized recoil comparison itself, scored onto the shared
 * evidence/VL buffer in {@link AbstractEvidenceCheck}.</p>
 */
public final class KnockbackCheck extends AbstractEvidenceCheck {

    public KnockbackCheck(ConfigManager configManager) {
        super("knockback", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.EXPENSIVE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof KnockbackSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        KnockbackSample kb = (KnockbackSample) sample;

        // Any one of these fully exempts the observation - each represents a legitimate
        // reason realized movement can diverge from the raw expected knockback vector,
        // rather than something to merely discount.
        if (kb.touchedWallInKbDirection() || kb.inLiquid() || kb.climbing() || kb.inVehicle()
                || kb.conflictingDamage() || kb.highPing() || kb.highJitter()) {
            return CheckOutcome.pass(id());
        }

        if (kb.expectedHorizontal() < this.configManager.knockbackMinExpectedHorizontal()) {
            return CheckOutcome.pass(id());
        }

        double toleratedRatio = 1.0D - this.configManager.knockbackTolerance();
        double horizontalRatio = clampRatio(kb.actualHorizontal() / kb.expectedHorizontal());

        // A sideways-only knockback (expectedVertical ~ 0) has nothing meaningful to compare
        // vertically, so that axis is treated as fully satisfied rather than penalized.
        double verticalRatio = kb.expectedVertical() > 1.0E-4D
                ? clampRatio(kb.actualVertical() / kb.expectedVertical())
                : 1.0D;

        // Whichever axis is more suppressed drives the score - catches a client that only
        // neutralizes one axis (e.g. horizontal-only NoKnockback) as well as a full cancel.
        double recoilRatio = Math.min(horizontalRatio, verticalRatio);

        if (recoilRatio >= toleratedRatio) {
            return CheckOutcome.pass(id());
        }

        double deficit = toleratedRatio - recoilRatio;
        double normalizedDeficit = Math.min(1.0D, deficit / toleratedRatio);
        double evidence = normalizedDeficit * this.configManager.knockbackFullNegationEvidence();

        String detail = String.format(
                "expectedH=%.3f actualH=%.3f expectedV=%.3f actualV=%.3f recoilRatio=%.2f ticks=%d",
                kb.expectedHorizontal(), kb.actualHorizontal(), kb.expectedVertical(), kb.actualVertical(),
                recoilRatio, kb.ticksObserved());

        return new CheckOutcome(id(), evidence, true, true, detail);
    }

    private static double clampRatio(double ratio) {
        if (!Double.isFinite(ratio)) {
            return 1.0D;
        }
        return Math.max(0.0D, Math.min(2.0D, ratio));
    }

    @Override
    protected double cancelConfidence() {
        return this.configManager.knockbackCancelConfidence();
    }

    @Override
    protected double cancelViolations() {
        return this.configManager.knockbackCancelViolations();
    }

    @Override
    protected double alertConfidence() {
        return this.configManager.knockbackAlertConfidence();
    }

    @Override
    protected double alertViolations() {
        return this.configManager.knockbackAlertViolations();
    }

    @Override
    protected int minConsecutiveFlags() {
        return this.configManager.knockbackMinConsecutiveFlags();
    }

    @Override
    protected long consecutiveWindowMillis() {
        return this.configManager.knockbackConsecutiveWindowMillis();
    }
}
