package com.skripted.sentinelcore.check;

import java.util.UUID;

/**
 * Marks an immutable event-derived observation that may be evaluated by a check.
 */
public interface CheckSample {
    UUID playerId();

    long timestamp();
}