package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;
import java.util.UUID;

/**
 * Captures a movement-packet gap that was large enough ({@code >= blink-gap-ms})
 * to be evaluated for "blink" (client-side freeze) abuse, i.e. the client
 * withholding packets while continuing to report a stable ping - as opposed to
 * an ordinary connection stall, which is signalled by a ping spike and handled
 * separately as a network-instability exemption.
 */
public record BlinkSample(UUID playerId, long timestamp, long gapMillis) implements CheckSample {
}
