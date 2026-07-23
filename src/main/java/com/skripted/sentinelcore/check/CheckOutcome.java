package com.skripted.sentinelcore.check;

/**
 * Represents evidence produced by an isolated check and its permitted response.
 */
public record CheckOutcome(String checkId, double evidence, boolean reportable, boolean cancelAction, String detail) {
    public static CheckOutcome pass(String checkId) {
        return new CheckOutcome(checkId, 0.0D, false, false, "");
    }
}