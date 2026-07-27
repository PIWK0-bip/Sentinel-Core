package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Captures the shortest eye-to-hitbox distance for a validated combat interaction,
 * along with the raw diagnostic inputs (ping, hitbox slack) needed to build a
 * human-readable evidence trail for staff.
 *
 * @param compensatedPingMillis the (clamped) attacker ping that was folded into {@code allowance}
 * @param hitboxDeviation extra slack applied on top of the base+ping allowance, e.g. a
 *                        learned per-player baseline adjustment; purely informational for staff
 */
public record ReachSample(UUID playerId, long timestamp, double distance, double allowance,
                           boolean obstructed, int compensatedPingMillis, double hitboxDeviation) implements CheckSample {

    /** Back-compat constructor for callers that don't yet supply the extra diagnostic fields. */
    public ReachSample(UUID playerId, long timestamp, double distance, double allowance, boolean obstructed) {
        this(playerId, timestamp, distance, allowance, obstructed, 0, 0.0D);
    }
}
