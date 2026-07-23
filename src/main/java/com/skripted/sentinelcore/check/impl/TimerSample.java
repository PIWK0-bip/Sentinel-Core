package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;
import java.util.UUID;

/**
 * Captures the elapsed real time between two consecutive movement packets
 * for timer-speed analysis.
 */
public record TimerSample(UUID playerId, long timestamp, long elapsedMillis) implements CheckSample {
}