package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Ground State Verification: compares the client-reported {@code onGround} flag against
 * the server's own AABB collision test (footprint probed at {@code y - 0.001}, computed
 * in {@code DetectionListener}). A client that reports {@code onGround = true} while the
 * server finds air beneath the bounding box is spoofing its ground state — typically to
 * suppress fall damage or to satisfy a Flight check's "must eventually touch ground"
 * requirement without actually descending.
 *
 * <p>This check is deliberately narrow and cheap: it does not evaluate vertical speed at
 * all (that's {@link FlightCheck}'s job), it only asks "does the client's claim match
 * physical reality". Legitimate misses (ladders, cobwebs, boats, a slime bounce mid-air,
 * post-knockback settle) are excluded via the same grace/exemption surface Flight uses so
 * the two checks stay consistent.</p>
 */
public final class GroundSpoofCheck extends AbstractEvidenceCheck {

    public GroundSpoofCheck(ConfigManager configManager) {
        super("ground-spoof", configManager);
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

        // Not claiming to be grounded - nothing to spoof.
        if (!vertical.onGround()) {
            return CheckOutcome.pass(id());
        }

        // Server agrees there's solid ground under the feet - no spoof.
        if (vertical.physicalGroundContact()) {
            return CheckOutcome.pass(id());
        }

        // Legitimate reasons the AABB probe can miss while the client is still
        // correctly reporting onGround: climbables/webs/water, vehicles, gliding,
        // riptiding, and the grace window granted after knockback/explosions/
        // slime-bed bounces/vehicle-exit/teleport (see PlayerProfile#grantVerticalGrace).
        if (vertical.touchingLadderOrWebOrWater() || vertical.insideVehicle()
                || vertical.gliding() || vertical.riptiding() || vertical.hasVerticalGrace()) {
            return CheckOutcome.pass(id());
        }

        double evidence = this.configManager.groundSpoofEvidenceScale();
        String detail = String.format("clientGround=true physicalGround=false delta=%.4f", vertical.verticalDelta());
        return new CheckOutcome(id(), evidence, true, true, detail);
    }

    @Override
    protected double cancelConfidence() {
        return this.configManager.groundSpoofCancelConfidence();
    }

    @Override
    protected double cancelViolations() {
        return this.configManager.groundSpoofCancelViolations();
    }

    @Override
    protected double alertConfidence() {
        return this.configManager.groundSpoofAlertConfidence();
    }

    @Override
    protected double alertViolations() {
        return this.configManager.groundSpoofAlertViolations();
    }

    @Override
    protected int minConsecutiveFlags() {
        return this.configManager.groundSpoofMinConsecutiveFlags();
    }
}
