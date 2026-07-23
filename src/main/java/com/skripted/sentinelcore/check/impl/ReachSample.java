package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Captures the shortest eye-to-hitbox distance for a validated combat interaction.
 */
public record ReachSample(UUID playerId, long timestamp, double distance, double allowance, boolean obstructed) implements CheckSample {
}