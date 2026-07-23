package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Represents an interaction timestamp used to update click cadence analysis.
 */
public record ClickSample(UUID playerId, long timestamp) implements CheckSample {
}