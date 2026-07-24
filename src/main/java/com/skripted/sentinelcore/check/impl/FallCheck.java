package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Monitors fall height against the damage actually applied on landing and reports a
 * mismatch to staff — it never cancels or corrects anything, since there is no
 * in-progress movement left to act on by the time damage is calculated; the fall has
 * already happened. This is intentionally an alert-only observation check, matching
 * the "monitor and notify" posture the rest of SentinelCore now uses in passive mode.
 *
 * <p>Vanilla falling deals no damage for the first 3 blocks and roughly 1 heart per
 * block beyond that (before armor/enchantment reduction), so a fall well past that
 * free distance that produces near-zero damage — with none of the legitimate
 * negating effects present — is the signature of a NoFall exploit.</p>
 */
public final class FallCheck extends AbstractEvidenceCheck {

    /** Vanilla's free-fall distance before damage begins to apply. */
    private static final double SAFE_FALL_DISTANCE = 3.0D;

    /** Below this distance, armor/enchantments/latency jitter can plausibly zero out damage on their own. */
    private static final double MINIMUM_SUSPICIOUS_DISTANCE = 5.0D;

    /** Damage at or below this is treated as "no damage" (rounding/partial-heart noise). */
    private static final double NEGLIGIBLE_DAMAGE = 0.2D;

    public FallCheck(ConfigManager configManager) {
        super("fall", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.MODERATE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof FallImpactSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof FallImpactSample fall)) {
            return CheckOutcome.pass(id());
        }

        if (fall.trackedFallDistance() < MINIMUM_SUSPICIOUS_DISTANCE
                || fall.hasSlowFalling()
                || fall.hasLevitation()
                || fall.damageTaken() > NEGLIGIBLE_DAMAGE) {
            return CheckOutcome.pass(id());
        }

        double expectedDamage = fall.trackedFallDistance() - SAFE_FALL_DISTANCE;
        // Feather Falling can reduce fall damage substantially (up to ~92% at level 4);
        // give it full benefit of the doubt rather than risk a false positive.
        if (fall.hasFeatherFalling()) {
            expectedDamage *= 0.2D;
        }
        if (expectedDamage <= NEGLIGIBLE_DAMAGE) {
            return CheckOutcome.pass(id());
        }

        double evidence = Math.min(10.0D, expectedDamage * 0.8D);
        String detail = String.format("fallDistance=%.2f damage=%.2f expected=%.2f",
                fall.trackedFallDistance(), fall.damageTaken(), expectedDamage);
        // Alert-only: cancelAction is always false here regardless of passive mode,
        // since by the time damage is computed there is no movement left to roll back.
        return new CheckOutcome(id(), evidence, true, false, detail);
    }
}
