package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.profile.NumericWindow;

/**
 * Detects clients sending movement packets at an accelerated rate (timer abuse)
 * by comparing the server-observed elapsed time against the expected tick duration.
 *
 * <p>A timer-speed cheat sends packets faster than 50ms intervals, allowing the
 * player to move more frequently than legitimate game mechanics permit.
 * This check tracks the ratio of expected ticks to observed time and flags
 * sustained deviation beyond tolerable limits.</p>
 */
public final class TimerCheck extends AbstractEvidenceCheck {

    private static final int MINIMUM_SAMPLES = 10;

    public TimerCheck(ConfigManager configManager) {
        super("timer", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.FILTER;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof TimerSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof TimerSample timer)) {
            return CheckOutcome.pass(id());
        }

        // Filter batch-processing artifacts: after a lag spike the server processes
        // queued packets with short elapsed times, which is not timer abuse.
        if (timer.elapsedMillis() < 25L) {
            return CheckOutcome.pass(id());
        }

        // Expected tick duration is always 50ms — the client's timer is independent
        // of server TPS. Using TPS-based effectiveTickMs would falsely flag timer
        // abuse during lag spikes.
        double ratio = 50.0D / (double) timer.elapsedMillis();

        NumericWindow ratios = context.profile().getTimerRatios();
        ratios.add(ratio);

        if (ratios.size() < MINIMUM_SAMPLES) {
            return CheckOutcome.pass(id());
        }

        double average = ratios.average();
        double stdDev = ratios.standardDeviation();

        // Timer speed: ratio > 1.0 means packets arrive faster than expected
        // (e.g., 1.5 = 50% faster than normal tick rate)
        if (average <= 1.12D) {
            return CheckOutcome.pass(id());
        }

        // Natural variance from lag produces high stdDev; low stdDev + high avg = cheat
        double normalizedStdDev = stdDev / Math.max(0.01D, average);
        if (normalizedStdDev > 0.35D) {
            // High variance suggests legitimate lag, not timer abuse
            return CheckOutcome.pass(id());
        }

        double excess = (average - 1.12D) / 0.5D; // normalize: 1.12 = 0, 1.62 = 1.0
        double evidence = Math.max(0.0D, excess * 4.0D);
        String detail = String.format("ratio=%.3f stddev=%.3f samples=%d tps=%.1f",
                average, stdDev, ratios.size(), context.tps());

        return new CheckOutcome(id(), evidence, true, true, detail);
    }
}