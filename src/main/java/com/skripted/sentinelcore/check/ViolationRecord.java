package com.skripted.sentinelcore.check;

import java.util.UUID;

/**
 * Immutable, post-evaluation evidence snapshot retained for staff inspection and
 * future cross-check correlation. It contains only server-observed data.
 */
public record ViolationRecord(
        String checkId,
        UUID playerId,
        long timestamp,
        double evidence,
        double confidence,
        double violations,
        double buffer,
        boolean reportable,
        boolean cancelAction,
        String detail
) {
}