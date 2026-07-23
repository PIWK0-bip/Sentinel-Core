package com.skripted.sentinelcore.calibration.ai;

import com.google.gson.JsonObject;
import com.skripted.sentinelcore.SentinelCorePlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Fully decoupled, optional HTTP client that forwards calibration JSON
 * payloads to an external AI scoring endpoint (e.g. the Gemini API).
 *
 * <p>Design goals:</p>
 * <ul>
 *   <li>Never touches the main thread - every request and retry runs on a
 *       dedicated scheduler.</li>
 *   <li>Never throws into calibration logic - all failures are caught,
 *       logged, and either queued for retry or dropped.</li>
 *   <li>If disabled (no API key configured) or the remote host is
 *       unreachable, calibration proceeds identically with no AI score.</li>
 * </ul>
 */
public final class AIHttpClient {

    private static final int[] BACKOFF_SECONDS = {2, 4, 8, 16};

    private final SentinelCorePlugin plugin;
    private final HttpClient httpClient;
    private final ScheduledExecutorService scheduler;
    private final ConcurrentLinkedQueue<PendingPayload> retryQueue = new ConcurrentLinkedQueue<>();

    private volatile boolean enabled;
    private volatile String apiKey;
    private volatile String endpoint;

    public AIHttpClient(SentinelCorePlugin plugin) {
        this.plugin = plugin;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .version(HttpClient.Version.HTTP_2)
                .build();
        this.scheduler = Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "SentinelCore-AIHttpClient");
            thread.setDaemon(true);
            return thread;
        });
        reloadConfig();
    }

    /** Re-reads endpoint/key/enabled from config.yml; safe to call on `/ac reload`. */
    public void reloadConfig() {
        var config = this.plugin.getConfig();
        this.enabled = config.getBoolean("active-calibration.ai.enabled", false);
        this.apiKey = config.getString("active-calibration.ai.api-key", "");
        this.endpoint = config.getString("active-calibration.ai.endpoint",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-1.5-flash:generateContent");
    }

    public boolean isEnabled() {
        return this.enabled && this.apiKey != null && !this.apiKey.isBlank();
    }

    /**
     * Submits a calibration JSON payload for AI scoring. Never blocks the
     * caller; the returned future completes with an empty confidence score
     * (never exceptionally) if the API is disabled, offline, or ultimately
     * drops the payload after backoff is exhausted.
     */
    public CompletableFuture<AIScoreResult> submit(String playerUuid, String calibrationJson) {
        if (!isEnabled()) {
            return CompletableFuture.completedFuture(AIScoreResult.unavailable());
        }

        CompletableFuture<AIScoreResult> future = new CompletableFuture<>();
        attempt(new PendingPayload(playerUuid, calibrationJson, 0), future);
        return future;
    }

    private void attempt(PendingPayload payload, CompletableFuture<AIScoreResult> future) {
        JsonObject body = new JsonObject();
        body.addProperty("playerUuid", payload.playerUuid);
        body.addProperty("calibrationData", payload.json);

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(URI.create(this.endpoint))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", this.apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
        } catch (Exception e) {
            // Malformed endpoint config, etc - fail silently, never interrupt calibration.
            this.plugin.getLogger().log(Level.WARNING, "AI endpoint misconfigured, dropping payload.", e);
            future.complete(AIScoreResult.unavailable());
            return;
        }

        this.httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .orTimeout(20, TimeUnit.SECONDS)
                .whenComplete((response, throwable) -> handleResult(payload, response, throwable, future));
    }

    private void handleResult(PendingPayload payload, HttpResponse<String> response, Throwable throwable,
                               CompletableFuture<AIScoreResult> future) {
        if (throwable != null) {
            // Network failure / timeout - queue for backoff retry, never propagate the error.
            scheduleRetry(payload, future, "network error: " + throwable.getMessage());
            return;
        }

        int status = response.statusCode();
        if (status == 429) {
            scheduleRetry(payload, future, "HTTP 429 rate limited");
            return;
        }
        if (status >= 500) {
            scheduleRetry(payload, future, "HTTP " + status + " server error");
            return;
        }
        if (status < 200 || status >= 300) {
            // Client error (bad key, malformed request, etc) - not retryable, fail silently.
            this.plugin.getLogger().warning("AI API rejected calibration payload permanently (HTTP " + status + ").");
            future.complete(AIScoreResult.unavailable());
            return;
        }

        try {
            double confidence = parseConfidence(response.body());
            future.complete(AIScoreResult.of(confidence));
        } catch (Exception e) {
            this.plugin.getLogger().log(Level.WARNING, "Failed to parse AI API response", e);
            future.complete(AIScoreResult.unavailable());
        }
    }

    private void scheduleRetry(PendingPayload payload, CompletableFuture<AIScoreResult> future, String reason) {
        if (payload.attempt >= BACKOFF_SECONDS.length) {
            this.plugin.getLogger().warning("AI API payload for " + payload.playerUuid
                    + " permanently dropped after " + payload.attempt + " retries (" + reason + ").");
            future.complete(AIScoreResult.unavailable());
            return;
        }

        int delaySeconds = BACKOFF_SECONDS[payload.attempt];
        PendingPayload next = payload.nextAttempt();
        this.retryQueue.add(next);
        this.plugin.getLogger().info("AI API backoff triggered for " + payload.playerUuid
                + " (" + reason + "), retrying in " + delaySeconds + "s [attempt " + next.attempt + "/"
                + BACKOFF_SECONDS.length + "]");

        this.scheduler.schedule(() -> {
            this.retryQueue.remove(next);
            attempt(next, future);
        }, delaySeconds, TimeUnit.SECONDS);
    }

    /** Minimal, defensive parse: expects {"confidence": 0.0-1.0} in the response body. */
    private double parseConfidence(String responseBody) {
        try {
            JsonObject json = com.google.gson.JsonParser.parseString(responseBody).getAsJsonObject();
            if (json.has("confidence")) {
                return json.get("confidence").getAsDouble();
            }
        } catch (Exception ignored) {
            // Fall through - unstructured / provider-specific response, treat as unscored.
        }
        return -1.0D;
    }

    public void shutdown() {
        this.scheduler.shutdownNow();
    }

    private record PendingPayload(String playerUuid, String json, int attempt) {
        PendingPayload nextAttempt() {
            return new PendingPayload(this.playerUuid, this.json, this.attempt + 1);
        }
    }

    /** Result of an AI scoring attempt. {@link #available()} is false if no score could be obtained. */
    public record AIScoreResult(boolean available, double confidence) {
        static AIScoreResult unavailable() {
            return new AIScoreResult(false, -1.0D);
        }

        static AIScoreResult of(double confidence) {
            return new AIScoreResult(true, confidence);
        }
    }
}
