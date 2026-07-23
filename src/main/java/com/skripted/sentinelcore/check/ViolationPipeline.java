package com.skripted.sentinelcore.check;

/**
 * Receives fully resolved, confidence-weighted evidence after a check has
 * updated its state. Implementations must return quickly on the server thread.
 */
@FunctionalInterface
public interface ViolationPipeline {
    void accept(ViolationRecord record);

    static ViolationPipeline noop() {
        return record -> {
        };
    }
}