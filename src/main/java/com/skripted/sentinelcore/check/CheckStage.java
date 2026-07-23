package com.skripted.sentinelcore.check;

/**
 * Classifies checks by execution cost so the registry can preserve cheap,
 * high-signal validation while reducing work during server pressure.
 */
public enum CheckStage {
    FILTER,
    MODERATE,
    EXPENSIVE
}