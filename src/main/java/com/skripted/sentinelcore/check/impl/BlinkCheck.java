package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects "blink" abuse: a client that withholds movement packets while
 * reporting a stable ping (ruling out an ordinary connection stall, which is
 * handled separately as a network-instability exemption in DetectionListener),
 * then flushes them in a burst. This is a common way to mask combat/aim
 * cheats, since actions taken during the freeze aren't reflected server-side
 * until the client "catches up".
 *
 * <p>Evidence is only dispatched once {@link com.skripted.sentinelcore.profile.PlayerProfile#getBlinkViolations()}
 * — a decaying accumulator fed by every qualifying gap — has crossed
 * {@code blink-violation-threshold}, so a single one-off stutter never flags;
 * only sustained or repeated freezing does.</p>
 */
public final class BlinkCheck extends AbstractEvidenceCheck {
    public BlinkCheck(ConfigManager configManager) {
        super("blink", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.FILTER;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof BlinkSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof BlinkSample blink)) {
            return CheckOutcome.pass(id());
        }

        double threshold = this.configManager.blinkViolationThreshold();
        double accumulated = context.profile().getBlinkViolations();
        if (accumulated < threshold) {
            return CheckOutcome.pass(id());
        }

        double evidence = accumulated - threshold + 1.0D;
        String detail = String.format("gap=%dms accumulated=%.2f threshold=%.2f",
                blink.gapMillis(), accumulated, threshold);
        return new CheckOutcome(id(), evidence, true, false, detail);
    }
}
