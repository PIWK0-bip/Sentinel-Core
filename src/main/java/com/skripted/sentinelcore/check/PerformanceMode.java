package com.skripted.sentinelcore.check;

import java.util.Locale;

/**
 * Defines the configured anti-cheat computation budget.
 */
public enum PerformanceMode {
    LITE,
    NORMAL,
    ULTRA;

    public static PerformanceMode fromConfig(String value) {
        if (value == null) {
            return NORMAL;
        }

        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return NORMAL;
        }
    }

    public PerformanceMode lower() {
        return switch (this) {
            case ULTRA -> NORMAL;
            case NORMAL, LITE -> LITE;
        };
    }
}