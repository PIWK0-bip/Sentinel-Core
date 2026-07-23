package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Captures the yaw and pitch delta from one movement update for rotation-pattern analysis.
 */
public record RotationSample(UUID playerId, long timestamp, float yawDelta, float pitchDelta) implements CheckSample {
}