package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Captures observed and simulated horizontal travel for one accepted movement update.
 */
public record MovementSample(UUID playerId, long timestamp, double observedDistance, double predictedLimit) implements CheckSample {
}