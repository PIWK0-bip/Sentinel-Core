package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Captures the eye-to-block-center distance for a validated block place/break interaction.
 */
public record BlockReachSample(UUID playerId, long timestamp, double distance, double allowance,
                                int compensatedPingMillis, boolean placing) implements CheckSample {
}
