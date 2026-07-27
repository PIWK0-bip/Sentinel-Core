package com.skripted.sentinelcore.config;

import com.skripted.sentinelcore.calibration.CalibrationKey;
import com.skripted.sentinelcore.check.PerformanceMode;
import lombok.Getter;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

/**
 * Provides typed access to SentinelCore's live-reloadable configuration.
 */
@Getter
public final class ConfigManager {
    private final JavaPlugin plugin;
    private FileConfiguration configuration;
    private boolean configurationDirty;

    // ---- cached hot-path values ----
    // These specific values are read on EVERY player movement and EVERY player attack,
    // for every online player - i.e. many times per second across the whole server.
    // YamlConfiguration.get*(String) re-walks a dotted path through nested maps on every
    // single call, so re-parsing these from scratch that often was a real, avoidable cost
    // on low-spec servers. They're computed once here and refreshed only when the config
    // actually reloads, instead of on every event.
    private long cachedExemptionDurationMillis;
    private long cachedMaximumMovementSampleMillis;
    private double cachedMaximumMovementTickMultiplier;
    private long cachedMovementRubberbandCooldownMillis;
    private long cachedMovementEnvironmentExemptionMillis;
    private double cachedReachBase;
    private double cachedReachHardCap;
    private double cachedBlockReachBase;
    private double cachedLatencyCompensationPerMillisecond;
    private int cachedMaximumCompensatedPingMillis;

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Reloads the plugin configuration and makes the latest values available.
     */
    public void reload() {
        this.plugin.reloadConfig();
        this.configuration = this.plugin.getConfig();
        migrateDefaults();
        validateConfiguration();
        cacheHotPathValues();
    }

    /** Refreshes the small set of cached hot-path fields - see the field comment above. */
    private void cacheHotPathValues() {
        this.cachedExemptionDurationMillis = this.configuration.getLong("general.exemption-duration-ms", 3000L);
        this.cachedMaximumMovementSampleMillis = this.configuration.getLong("general.maximum-movement-sample-ms", 150L);
        this.cachedMaximumMovementTickMultiplier = this.configuration.getDouble("general.maximum-movement-tick-multiplier", 3.0D);
        this.cachedMovementRubberbandCooldownMillis = this.configuration.getLong("checks.movement.rubberband-cooldown-ms", 1_500L);
        this.cachedMovementEnvironmentExemptionMillis = this.configuration.getLong("checks.movement.environment-exemption-ms", 750L);
        this.cachedReachBase = this.configuration.getDouble("checks.reach.base-reach", 3.0D);
        this.cachedReachHardCap = this.configuration.getDouble("checks.reach.hard-cap", 3.15D);
        this.cachedBlockReachBase = this.configuration.getDouble("checks.block-reach.base-reach", 4.5D);
        this.cachedLatencyCompensationPerMillisecond = this.configuration.getDouble("checks.reach.latency-compensation-per-ms", 0.0025D);
        this.cachedMaximumCompensatedPingMillis = this.configuration.getInt("checks.reach.maximum-compensated-ping-ms", 300);
    }

    private void migrateDefaults() {
        try (InputStream resource = this.plugin.getResource("config.yml")) {
            if (resource == null) {
                return;
            }

            try (Reader reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
                FileConfiguration defaults = YamlConfiguration.loadConfiguration(reader);
                boolean changed = false;
                for (String key : defaults.getKeys(true)) {
                    if (!defaults.isConfigurationSection(key) && !this.configuration.contains(key)) {
                        this.configuration.set(key, defaults.get(key));
                        changed = true;
                    }
                }

                int bundledVersion = defaults.getInt("config-version", 1);
                if (this.configuration.getInt("config-version", 0) < bundledVersion) {
                    this.configuration.set("config-version", bundledVersion);
                    changed = true;
                }

                if (changed) {
                    backupConfiguration();
                    this.plugin.saveConfig();
                }
            }
        } catch (IOException exception) {
            this.plugin.getLogger().warning("Unable to migrate SentinelCore configuration: " + exception.getMessage());
        }
    }

    private void backupConfiguration() throws IOException {
        Path config = this.plugin.getDataFolder().toPath().resolve("config.yml");
        if (Files.isRegularFile(config)) {
            Files.copy(config, config.resolveSibling("config.yml." + Instant.now().toEpochMilli() + ".bak"), StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    private void validateConfiguration() {
        this.configurationDirty = false;
        validateRange("general.minimum-tps", 18.5D, 1.0D, 20.0D);
        validateRange("general.maximum-movement-sample-ms", 150.0D, 50.0D, 1_000.0D);
        validateRange("general.maximum-movement-tick-multiplier", 3.0D, 1.0D, 5.0D);
        validateRange("general.action-confidence", 0.86D, 0.0D, 1.0D);
        validateRange("general.action-violations", 8.0D, 0.1D, 100.0D);
        validateRange("general.maximum-violations", 20.0D, 0.1D, 1_000.0D);
        validateRange("general.maximum-buffer", 12.0D, 0.1D, 1_000.0D);
        validateRange("general.confidence-gain-scale", 18.0D, 0.01D, 1_000.0D);
        validateRange("general.violation-decay-per-second", 0.22D, 0.0D, 100.0D);
        validateRange("general.buffer-decay-per-second", 0.16D, 0.0D, 100.0D);
        validateRange("general.confidence-decay-per-second", 0.012D, 0.0D, 1.0D);
        validateRange("general.long-term-risk-decay-per-hour", 0.05D, 0.0D, 1.0D);
        validateRange("enforcement.kick-violations", 0.0D, 0.0D, 1_000.0D);
        validateRange("enforcement.ban-violations", 0.0D, 0.0D, 1_000.0D);
        validateRange("general.state-cleanup-interval-ticks", 600.0D, 20.0D, 72_000.0D);
        validateRange("performance.adaptive-player-threshold", 500.0D, 1.0D, 10_000.0D);
        validateRange("performance.expensive-check-escalation-window-ms", 4_000.0D, 100.0D, 60_000.0D);
        for (PerformanceMode mode : PerformanceMode.values()) {
            validateRange("performance." + mode.name().toLowerCase(java.util.Locale.ROOT) + ".tick-sampling-rate", 1.0D, 1.0D, 20.0D);
        }
        validateRange("checks.movement.tolerance", 1.16D, 1.0D, 3.0D);
        validateRange("checks.movement.safety-margin", 1.5D, 1.0D, 3.0D);
        validateRange("checks.movement.vehicle-safety-multiplier", 1.8D, 1.0D, 5.0D);
        validateRange("checks.movement.elytra-firework-speed", 2.5D, 0.5D, 8.0D);
        validateRange("checks.movement.elytra-safety-multiplier", 1.6D, 1.0D, 3.0D);
        validateRange("checks.movement.riptide-maximum-speed", 3.0D, 0.5D, 8.0D);
        validateRange("checks.movement.velocity-window-ms", 500.0D, 50.0D, 5_000.0D);
        validateRange("checks.movement.velocity-minimum", 0.25D, 0.0D, 5.0D);
        validateRange("checks.movement.velocity-boost-factor", 0.5D, 0.0D, 5.0D);
        validateRange("checks.movement.velocity-boost-multiplier", 1.3D, 1.0D, 5.0D);
        validateRange("checks.movement.cancel-confidence", 0.92D, 0.0D, 1.0D);
        validateRange("checks.movement.cancel-violations", 5.0D, 0.1D, 100.0D);
        validateRange("checks.movement.alert-confidence", 0.96D, 0.0D, 1.0D);
        validateRange("checks.movement.alert-violations", 9.0D, 0.1D, 100.0D);
        validateRange("checks.movement.min-consecutive-flags", 3.0D, 1.0D, 20.0D);
        validateRange("checks.movement.consecutive-window-ms", 1_000.0D, 100.0D, 5_000.0D);
        validateRange("checks.movement.rubberband-cooldown-ms", 1_500.0D, 250.0D, 60_000.0D);
        validateRange("checks.movement.environment-exemption-ms", 750.0D, 100.0D, 10_000.0D);
        validateRange("checks.movement.climbing-tolerance-multiplier", 1.8D, 1.0D, 5.0D);
        validateRange("checks.movement.liquid-tolerance-multiplier", 1.4D, 1.0D, 5.0D);
        validateRange("checks.vertical-motion.maximum-ascent-per-tick", 0.62D, 0.42D, 3.0D);
        validateRange("checks.vertical-motion.evidence-scale", 2.5D, 0.1D, 20.0D);
        validateRange("checks.flight.hover-ticks", 5.0D, 1.0D, 100.0D);
        validateRange("checks.flight.hover-threshold", 0.005D, 0.0001D, 0.5D);
        validateRange("checks.flight.hover-evidence-scale", 2.0D, 0.01D, 20.0D);
        validateRange("checks.flight.motion-tolerance", 0.03D, 0.001D, 1.0D);
        validateRange("checks.flight.motion-minimum-samples", 2.0D, 1.0D, 20.0D);
        validateRange("checks.flight.motion-evidence-scale", 2.0D, 0.01D, 20.0D);
        validateRange("checks.flight.cancel-confidence", 0.86D, 0.0D, 1.0D);
        validateRange("checks.flight.correction-violations", 5.0D, 0.1D, 100.0D);
        validateRange("checks.flight.alert-confidence", 0.86D, 0.0D, 1.0D);
        validateRange("checks.flight.alert-violations", 8.0D, 0.1D, 100.0D);
        validateRange("checks.flight.min-consecutive-flags", 2.0D, 1.0D, 20.0D);
        validateRange("checks.ground-spoof.evidence-scale", 3.0D, 0.1D, 20.0D);
        validateRange("checks.ground-spoof.cancel-confidence", 0.86D, 0.0D, 1.0D);
        validateRange("checks.ground-spoof.cancel-violations", 5.0D, 0.1D, 100.0D);
        validateRange("checks.ground-spoof.alert-confidence", 0.86D, 0.0D, 1.0D);
        validateRange("checks.ground-spoof.alert-violations", 8.0D, 0.1D, 100.0D);
        validateRange("checks.ground-spoof.min-consecutive-flags", 1.0D, 1.0D, 20.0D);
        validateRange("checks.flight.grace.knockback-ms-per-velocity-unit", 400.0D, 0.0D, 5_000.0D);
        validateRange("checks.flight.grace.knockback-minimum-ms", 200.0D, 0.0D, 5_000.0D);
        validateRange("checks.flight.grace.knockback-maximum-ms", 2_000.0D, 0.0D, 20_000.0D);
        validateRange("checks.flight.grace.bounce-ms", 600.0D, 0.0D, 5_000.0D);
        validateRange("checks.flight.grace.vehicle-exit-ms", 500.0D, 0.0D, 10_000.0D);
        validateRange("checks.click-pattern.maximum-cps", 18.0D, 1.0D, 100.0D);
        validateRange("checks.click-pattern.minimum-variance", 5.5D, 0.1D, 100.0D);
        validateRange("checks.click-pattern.long-term-minimum-samples", 160.0D, 30.0D, 512.0D);
        validateRange("checks.click-pattern.long-term-evidence-scale", 0.8D, 0.0D, 10.0D);
        validateRange("checks.reach.base-reach", 3.05D, 2.0D, 6.0D);
        validateRange("checks.reach.latency-compensation-per-ms", 0.0025D, 0.0D, 0.01D);
        validateRange("checks.reach.maximum-compensated-ping-ms", 300.0D, 0.0D, 1_000.0D);
        validateRange("checks.rotation.minimum-samples", 40.0D, 10.0D, 80.0D);
        validateRange("checks.rotation.maximum-yaw-delta", 160.0D, 1.0D, 360.0D);
        validateRange("checks.rotation.maximum-pitch-delta", 85.0D, 1.0D, 180.0D);
        validateRange("checks.rotation.minimum-mean-delta", 0.05D, 0.001D, 10.0D);
        validateRange("checks.rotation.maximum-quantization-ratio", 0.85D, 0.0D, 1.0D);
        validateRange("checks.rotation.evidence-scale", 1.0D, 0.0D, 10.0D);
        validateRange("checks.rotation.max-delta-weight", 2.0D, 0.0D, 10.0D);
        validateRange("checks.rotation.quantization-weight", 3.0D, 0.0D, 10.0D);
        validateRange("checks.rotation.expected-stddev-ratio", 0.35D, 0.01D, 2.0D);
        validateRange("checks.rotation.smoothness-weight", 2.0D, 0.0D, 10.0D);
        validateRange("checks.rotation.over-humanization-threshold", 1.5D, 1.0D, 5.0D);
        validateRange("checks.rotation.over-humanization-weight", 1.5D, 0.0D, 10.0D);
        validateRange("checks.rotation.micro-correction-expected-ratio", 0.15D, 0.0D, 1.0D);
        validateRange("checks.rotation.micro-correction-weight", 2.0D, 0.0D, 10.0D);
        validateRange("calibration.interval-ticks", 36_000.0D, 1_200.0D, 720_000.0D);
        validateRange("active-calibration.session-duration-ticks", 72_000.0D, 1_200.0D, 720_000.0D);
        validateRange("calibration.population-window-size", 4_000.0D, 100.0D, 50_000.0D);
        validateRange("calibration.min-samples", 300.0D, 10.0D, 50_000.0D);
        validateRange("calibration.min-distinct-players", 8.0D, 1.0D, 1_000.0D);
        validateRange("calibration.upper-percentile", 99.0D, 50.0D, 100.0D);
        validateRange("calibration.lower-percentile", 1.0D, 0.0D, 50.0D);
        validateRange("calibration.safety-factor", 1.10D, 1.0D, 2.0D);
        validateRange("calibration.max-step-per-cycle", 0.03D, 0.001D, 0.5D);
        validateRange("calibration.min-change-threshold", 0.005D, 0.0001D, 0.2D);
        validateRange("calibration.hard-min-multiplier", 0.70D, 0.1D, 1.0D);
        validateRange("calibration.hard-max-multiplier", 1.40D, 1.0D, 3.0D);
        validateRange("calibration.min-session-ms", 300_000.0D, 0.0D, 3_600_000.0D);
        validateRange("calibration.suspicion-lookback-ms", 900_000.0D, 0.0D, 21_600_000.0D);
        validateRange("calibration.sample-max-age-ms", 21_600_000.0D, 300_000.0D, 604_800_000.0D);

        validateRange("checks.knockback.sync-window-ticks", 3.0D, 1.0D, 3.0D);
        validateRange("checks.knockback.sync-timeout-ms", 300.0D, 50.0D, 2_000.0D);
        validateRange("checks.knockback.min-expected-horizontal", 0.05D, 0.0D, 1.0D);
        validateRange("checks.knockback.tolerance", 0.20D, 0.0D, 0.9D);
        validateRange("checks.knockback.full-negation-evidence", 3.0D, 0.0D, 10.0D);
        validateRange("checks.knockback.combat-correlation-window-ms", 150.0D, 20.0D, 1_000.0D);
        validateRange("checks.knockback.max-safe-ping-ms", 300.0D, 50.0D, 2_000.0D);
        validateRange("checks.knockback.max-ping-jitter-ms", 150.0D, 20.0D, 1_000.0D);
        validateRange("checks.knockback.min-consecutive-flags", 2.0D, 1.0D, 10.0D);
        validateRange("checks.knockback.consecutive-window-ms", 1_500.0D, 200.0D, 10_000.0D);
        validateRange("calibration.player.min-samples", 200.0D, 10.0D, 50_000.0D);
        validateRange("calibration.player.min-multiplier", 0.93D, 0.5D, 1.0D);
        validateRange("calibration.player.max-multiplier", 1.07D, 1.0D, 2.0D);
        validateRange("calibration.player.max-step-per-cycle", 0.015D, 0.001D, 0.5D);
        for (CalibrationKey key : CalibrationKey.values()) {
            validateRange("calibration.bounds." + key.id() + ".min", key.defaultMinMultiplier(), 0.1D, 1.0D);
            validateRange("calibration.bounds." + key.id() + ".max", key.defaultMaxMultiplier(), 1.0D, 3.0D);
        }
        if (this.configurationDirty) {
            this.plugin.saveConfig();
        }
    }

    private void validateRange(String key, double fallback, double minimum, double maximum) {
        Object value = this.configuration.get(key);
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())
                || number.doubleValue() < minimum || number.doubleValue() > maximum) {
            this.plugin.getLogger().warning("Invalid config value for " + key + "; using " + fallback + ".");
            this.configuration.set(key, fallback);
            this.configurationDirty = true;
        }
    }

    public boolean isCheckEnabled(String checkId) {
        return this.configuration.getBoolean("checks." + checkId + ".enabled", true);
    }

    /**
     * When {@code true} (the default), no check may cancel a movement/attack event or
     * rubberband the player back — evidence is still gathered, scored, and reported to
     * staff exactly as before, just without any client-visible correction. Set to
     * {@code false} to restore active enforcement (event cancellation + rubberband).
     */
    public boolean passiveMode() {
        return this.configuration.getBoolean("general.passive-mode", true);
    }

    public String performanceMode() {
        return this.configuration.getString("performance.mode", "normal");
    }

    public int performanceTickSamplingRate(PerformanceMode mode) {
        return this.configuration.getInt("performance." + mode.name().toLowerCase(java.util.Locale.ROOT) + ".tick-sampling-rate", 1);
    }

    public boolean performanceDisableCrossCorrelation(PerformanceMode mode) {
        return this.configuration.getBoolean("performance." + mode.name().toLowerCase(java.util.Locale.ROOT) + ".disable-cross-correlation", false);
    }

    public boolean performanceBehavioralFingerprinting() {
        return this.configuration.getBoolean("performance.ultra.behavioral-fingerprinting", true);
    }

    public boolean performanceFeatureLogging() {
        return this.configuration.getBoolean("performance.ultra.ml-feature-logging", true);
    }

    public boolean performanceReplayBufferEnabled() {
        return this.configuration.getBoolean("performance.ultra.replay-buffer-enabled", true);
    }

    public int adaptivePlayerThreshold() {
        return this.configuration.getInt("performance.adaptive-player-threshold", 500);
    }

    public long expensiveCheckEscalationWindowMillis() {
        return this.configuration.getLong("performance.expensive-check-escalation-window-ms", 4_000L);
    }

    public double minimumTps() {
        return this.configuration.getDouble("general.minimum-tps", 18.5D);
    }

    public long exemptionDurationMillis() {
        return this.cachedExemptionDurationMillis;
    }

    public long maximumMovementSampleMillis() {
        return this.cachedMaximumMovementSampleMillis;
    }

    public double maximumMovementTickMultiplier() {
        return this.cachedMaximumMovementTickMultiplier;
    }

    public double actionConfidence() {
        return this.configuration.getDouble("general.action-confidence", 0.86D);
    }

    public double actionViolations() {
        return this.configuration.getDouble("general.action-violations", 8.0D);
    }

    public double maximumViolations() {
        return this.configuration.getDouble("general.maximum-violations", 20.0D);
    }

    public double maximumBuffer() {
        return this.configuration.getDouble("general.maximum-buffer", 12.0D);
    }

    public double confidenceGainScale() {
        return this.configuration.getDouble("general.confidence-gain-scale", 18.0D);
    }

    public double violationDecayPerSecond() {
        return this.configuration.getDouble("general.violation-decay-per-second", 0.22D);
    }

    public double bufferDecayPerSecond() {
        return this.configuration.getDouble("general.buffer-decay-per-second", 0.16D);
    }

    public double confidenceDecayPerSecond() {
        return this.configuration.getDouble("general.confidence-decay-per-second", 0.012D);
    }

    public double longTermRiskDecayPerHour() {
        return this.configuration.getDouble("general.long-term-risk-decay-per-hour", 0.05D);
    }

    public double enforcementKickViolations() {
        return this.configuration.getDouble("enforcement.kick-violations", 0.0D);
    }

    public double enforcementBanViolations() {
        return this.configuration.getDouble("enforcement.ban-violations", 0.0D);
    }

    public String enforcementKickCommand() {
        return this.configuration.getString("enforcement.kick-command", "kick {player} Suspicious activity detected");
    }

    public String enforcementBanCommand() {
        return this.configuration.getString("enforcement.ban-command", "ban {player} Repeated cheat detection");
    }

    public long stateCleanupIntervalTicks() {
        return this.configuration.getLong("general.state-cleanup-interval-ticks", 600L);
    }

    public double rewardBuffer() {
        return this.configuration.getDouble("general.reward-buffer", 0.35D);
    }

    public double rewardViolations() {
        return this.configuration.getDouble("general.reward-violations", 0.12D);
    }

    public double rewardConfidence() {
        return this.configuration.getDouble("general.reward-confidence", 0.006D);
    }

    public long alertCooldownMillis() {
        return this.configuration.getLong("general.alert-cooldown-ms", 10_000L);
    }

    public String alertPermission() {
        return this.configuration.getString("general.alert-permission", "sentinelcore.alerts");
    }

    public String bypassPermission() {
        return this.configuration.getString("general.bypass-permission", "sentinelcore.bypass");
    }

    public double movementTolerance() {
        return this.configuration.getDouble("checks.movement.tolerance", 1.16D);
    }

    public double movementEvidenceScale() {
        return this.configuration.getDouble("checks.movement.evidence-scale", 2.4D);
    }

    public double movementBaselineAdmissionRatio() {
        return this.configuration.getDouble("checks.movement.baseline-admission-ratio", 1.0D);
    }

    public double movementSafetyMargin() {
        return this.configuration.getDouble("checks.movement.safety-margin", 1.5D);
    }

    public double movementVehicleSafetyMultiplier() {
        return this.configuration.getDouble("checks.movement.vehicle-safety-multiplier", 1.8D);
    }

    public double movementElytraFireworkSpeed() {
        return this.configuration.getDouble("checks.movement.elytra-firework-speed", 2.5D);
    }

    public double movementElytraSafetyMultiplier() {
        return this.configuration.getDouble("checks.movement.elytra-safety-multiplier", 1.6D);
    }

    public double movementRiptideMaximumSpeed() {
        return this.configuration.getDouble("checks.movement.riptide-maximum-speed", 3.0D);
    }

    public long movementVelocityWindowMillis() {
        return this.configuration.getLong("checks.movement.velocity-window-ms", 500L);
    }

    public double movementVelocityMinimum() {
        return this.configuration.getDouble("checks.movement.velocity-minimum", 0.25D);
    }

    public double movementVelocityBoostFactor() {
        return this.configuration.getDouble("checks.movement.velocity-boost-factor", 0.5D);
    }

    public double movementVelocityBoostMultiplier() {
        return this.configuration.getDouble("checks.movement.velocity-boost-multiplier", 1.3D);
    }

    public double movementCancelConfidence() {
        return this.configuration.contains("checks.movement.cancel-confidence")
                ? this.configuration.getDouble("checks.movement.cancel-confidence", 0.92D) : this.actionConfidence();
    }

    public double movementCancelViolations() {
        return this.configuration.contains("checks.movement.cancel-violations")
                ? this.configuration.getDouble("checks.movement.cancel-violations", 5.0D) : this.actionViolations();
    }

    public double movementAlertConfidence() {
        return this.configuration.contains("checks.movement.alert-confidence")
                ? this.configuration.getDouble("checks.movement.alert-confidence", 0.96D) : this.actionConfidence();
    }

    public double movementAlertViolations() {
        return this.configuration.contains("checks.movement.alert-violations")
                ? this.configuration.getDouble("checks.movement.alert-violations", 9.0D) : this.actionViolations();
    }

    public int movementMinConsecutiveFlags() {
        return Math.max(1, this.configuration.getInt("checks.movement.min-consecutive-flags", 3));
    }

    public long movementConsecutiveWindowMillis() {
        return this.configuration.getLong("checks.movement.consecutive-window-ms", 1_000L);
    }

    public long movementRubberbandCooldownMillis() {
        return this.cachedMovementRubberbandCooldownMillis;
    }

    public long movementEnvironmentExemptionMillis() {
        return this.cachedMovementEnvironmentExemptionMillis;
    }

    /** Minimum single-tick ping increase (ms) treated as a connection stall/timeout symptom rather than jitter. */
    public int movementPingSpikeDeltaMillis() {
        return this.configuration.getInt("checks.movement.ping-spike-delta-ms", 250);
    }

    /** Exemption duration granted when a ping spike is detected, covering the queued-packet-burst catch-up. */
    public long movementPingSpikeExemptionMillis() {
        return this.configuration.getLong("checks.movement.ping-spike-exemption-ms", 2_000L);
    }

    /** Minimum permitted ratio while the player is on/near a climbable block (ladder, vine, scaffolding, etc.). */
    public double movementClimbingToleranceMultiplier() {
        return this.configuration.getDouble("checks.movement.climbing-tolerance-multiplier", 1.8D);
    }

    /** Minimum permitted ratio while the player is in water, lava, a bubble column, or riptiding. */
    public double movementLiquidToleranceMultiplier() {
        return this.configuration.getDouble("checks.movement.liquid-tolerance-multiplier", 1.4D);
    }

    public double verticalMaximumAscentPerTick() {
        return this.configuration.getDouble("checks.vertical-motion.maximum-ascent-per-tick", 0.62D);
    }

    public double verticalEvidenceScale() {
        return this.configuration.getDouble("checks.vertical-motion.evidence-scale", 2.5D);
    }

    // ---- flight (hover + motionY curve) ----

    /** Consecutive near-zero-ΔY airborne ticks before the hover vector produces evidence. */
    public int flightHoverTicks() {
        return this.configuration.getInt("checks.flight.hover-ticks", 5);
    }

    /** |ΔY| at or below this is treated as "not moving" for hover purposes. */
    public double flightHoverThreshold() {
        return this.configuration.getDouble("checks.flight.hover-threshold", 0.005D);
    }

    public double flightHoverEvidenceScale() {
        return this.configuration.getDouble("checks.flight.hover-evidence-scale", 2.0D);
    }

    /** Allowable deviation between observed ΔY and the vY(t) = (vY(t-1) - 0.08) * 0.98 projection. */
    public double flightMotionTolerance() {
        return this.configuration.getDouble("checks.flight.motion-tolerance", 0.03D);
    }

    /** Consecutive mismatched ticks required before the motionY vector produces evidence - absorbs one-tick lag spikes. */
    public int flightMotionMinimumSamples() {
        return this.configuration.getInt("checks.flight.motion-minimum-samples", 2);
    }

    public double flightMotionEvidenceScale() {
        return this.configuration.getDouble("checks.flight.motion-evidence-scale", 2.0D);
    }

    public double flightCancelConfidence() {
        return this.configuration.getDouble("checks.flight.cancel-confidence", this.configuration.getDouble("general.action-confidence", 0.86D));
    }

    /** VL threshold past which a position correction (revert to safe ground location) is applied. */
    public double flightCorrectionViolations() {
        return this.configuration.getDouble("checks.flight.correction-violations", 5.0D);
    }

    public double flightAlertConfidence() {
        return this.configuration.getDouble("checks.flight.alert-confidence", this.configuration.getDouble("general.action-confidence", 0.86D));
    }

    public double flightAlertViolations() {
        return this.configuration.getDouble("checks.flight.alert-violations", this.configuration.getDouble("general.action-violations", 8.0D));
    }

    public int flightMinConsecutiveFlags() {
        return this.configuration.getInt("checks.flight.min-consecutive-flags", 2);
    }

    // ---- ground spoof ----

    public double groundSpoofEvidenceScale() {
        return this.configuration.getDouble("checks.ground-spoof.evidence-scale", 3.0D);
    }

    public double groundSpoofCancelConfidence() {
        return this.configuration.getDouble("checks.ground-spoof.cancel-confidence", this.configuration.getDouble("general.action-confidence", 0.86D));
    }

    public double groundSpoofCancelViolations() {
        return this.configuration.getDouble("checks.ground-spoof.cancel-violations", 5.0D);
    }

    public double groundSpoofAlertConfidence() {
        return this.configuration.getDouble("checks.ground-spoof.alert-confidence", this.configuration.getDouble("general.action-confidence", 0.86D));
    }

    public double groundSpoofAlertViolations() {
        return this.configuration.getDouble("checks.ground-spoof.alert-violations", this.configuration.getDouble("general.action-violations", 8.0D));
    }

    public int groundSpoofMinConsecutiveFlags() {
        return this.configuration.getInt("checks.ground-spoof.min-consecutive-flags", 1);
    }

    // ---- vertical grace periods (Rule 3: Vertical Impulse Budget & Grace Periods) ----

    /** Grace window granted per 1.0 of server-issued knockback/explosion velocity magnitude. */
    public long verticalGraceKnockbackMillisPerUnit() {
        return this.configuration.getLong("checks.flight.grace.knockback-ms-per-velocity-unit", 400L);
    }

    public long verticalGraceKnockbackMinimumMillis() {
        return this.configuration.getLong("checks.flight.grace.knockback-minimum-ms", 200L);
    }

    public long verticalGraceKnockbackMaximumMillis() {
        return this.configuration.getLong("checks.flight.grace.knockback-maximum-ms", 2_000L);
    }

    /** Grace window granted on Slime Block / Bed bounce contact. */
    public long verticalGraceBounceMillis() {
        return this.configuration.getLong("checks.flight.grace.bounce-ms", 600L);
    }

    /** Grace window granted on vehicle exit (Rule 3: "10 ticks of leniency" ≈ 500ms). */
    public long verticalGraceVehicleExitMillis() {
        return this.configuration.getLong("checks.flight.grace.vehicle-exit-ms", 500L);
    }

    public double stepMaximumHeight() {
        return this.configuration.getDouble("checks.step.maximum-height", 0.65D);
    }

    public double stepEvidenceScale() {
        return this.configuration.getDouble("checks.step.evidence-scale", 2.0D);
    }

    public int clickMinimumSamples() {
        return this.configuration.getInt("checks.click-pattern.minimum-samples", 25);
    }

    public double clickMaximumCps() {
        return this.configuration.getDouble("checks.click-pattern.maximum-cps", 18.0D);
    }

    public double clickMinimumVariance() {
        return this.configuration.getDouble("checks.click-pattern.minimum-variance", 5.5D);
    }

    public double clickEvidenceScale() {
        return this.configuration.getDouble("checks.click-pattern.evidence-scale", 1.5D);
    }

    public int clickLongTermMinimumSamples() {
        return this.configuration.getInt("checks.click-pattern.long-term-minimum-samples", 160);
    }

    public double clickLongTermEvidenceScale() {
        return this.configuration.getDouble("checks.click-pattern.long-term-evidence-scale", 0.8D);
    }

    public double reachBase() {
        return this.cachedReachBase;
    }

    /**
     * Absolute ceiling on the ping-compensated combat reach allowance. Vanilla's net combat
     * reach is 3.0 blocks; this permits a small, bounded amount of extra slack for latency
     * compensation and hitbox/tick interpolation, but never an unbounded amount no matter how
     * high a player's reported ping is.
     */
    public double reachHardCap() {
        return this.cachedReachHardCap;
    }

    /** Base allowance (blocks, eye-to-block-center) for the block-interaction reach check. */
    public double blockReachBase() {
        return this.cachedBlockReachBase;
    }

    public double blockReachEvidenceScale() {
        return this.configuration.getDouble("checks.block-reach.evidence-scale", 2.0D);
    }

    public double latencyCompensationPerMillisecond() {
        return this.cachedLatencyCompensationPerMillisecond;
    }

    public int maximumCompensatedPingMillis() {
        return this.cachedMaximumCompensatedPingMillis;
    }

    public double reachEvidenceScale() {
        return this.configuration.getDouble("checks.reach.evidence-scale", 2.0D);
    }

    public double reachBaselineAdmissionMargin() {
        return this.configuration.getDouble("checks.reach.baseline-admission-margin", 0.0D);
    }

    public int rotationMinimumSamples() {
        return this.configuration.getInt("checks.rotation.minimum-samples", 40);
    }

    public double rotationMaximumYawDelta() {
        return this.configuration.getDouble("checks.rotation.maximum-yaw-delta", 160.0D);
    }

    public double rotationMaximumPitchDelta() {
        return this.configuration.getDouble("checks.rotation.maximum-pitch-delta", 85.0D);
    }

    public double rotationMinimumMeanDelta() {
        return this.configuration.getDouble("checks.rotation.minimum-mean-delta", 0.05D);
    }

    public double rotationMaximumQuantizationRatio() {
        return this.configuration.getDouble("checks.rotation.maximum-quantization-ratio", 0.85D);
    }

    public double rotationEvidenceScale() {
        return this.configuration.getDouble("checks.rotation.evidence-scale", 1.0D);
    }

    /** Weight applied to instantaneous max-yaw/pitch-delta excess over the configured maximum. */
    public double rotationMaxDeltaWeight() {
        return this.configuration.getDouble("checks.rotation.max-delta-weight", 2.0D);
    }

    /** Weight applied to GCD-quantization-ratio excess over the configured maximum. */
    public double rotationQuantizationWeight() {
        return this.configuration.getDouble("checks.rotation.quantization-weight", 3.0D);
    }

    /** Ratio of mean delta used as the expected standard deviation for the smoothness/over-humanization heuristics. */
    public double rotationExpectedStdDevRatio() {
        return this.configuration.getDouble("checks.rotation.expected-stddev-ratio", 0.35D);
    }

    /** Weight applied to the too-smooth (low variance) anomaly score. */
    public double rotationSmoothnessWeight() {
        return this.configuration.getDouble("checks.rotation.smoothness-weight", 2.0D);
    }

    /** Multiple of the mean delta above which variance is considered artificially over-humanized. */
    public double rotationOverHumanizationThreshold() {
        return this.configuration.getDouble("checks.rotation.over-humanization-threshold", 1.5D);
    }

    /** Weight applied to the over-humanization (too-random) anomaly score. */
    public double rotationOverHumanizationWeight() {
        return this.configuration.getDouble("checks.rotation.over-humanization-weight", 1.5D);
    }

    /** Expected fraction of yaw deltas that are natural human micro-corrections. */
    public double rotationMicroCorrectionExpectedRatio() {
        return this.configuration.getDouble("checks.rotation.micro-correction-expected-ratio", 0.15D);
    }

    /** Weight applied to the missing-micro-correction anomaly score. */
    public double rotationMicroCorrectionWeight() {
        return this.configuration.getDouble("checks.rotation.micro-correction-weight", 2.0D);
    }

    /**
     * When true (default), the rotation check is skipped entirely while the
     * player is swimming/in liquid or on a climbable block. View-bob from
     * water physics and the rapid look corrections players make while
     * fighting on a ladder or in water both resemble the smoothness/quantization
     * anomalies this check looks for, so it exempts those states rather than
     * trying to model them statistically.
     */
    public boolean rotationExemptWhileSwimmingOrClimbing() {
        return this.configuration.getBoolean("checks.rotation.exempt-while-swimming-or-climbing", true);
    }

    public double blinkViolationThreshold() {
        return this.configuration.getDouble("general.blink-violation-threshold", 3.0D);
    }

    public long blinkGapMs() {
        return this.configuration.getLong("general.blink-gap-ms", 500L);
    }

    public String message(String key, String fallback) {
        String value = this.configuration.getString("messages." + key, fallback);
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    public String prefix() {
        return message("prefix", "&8[&bSentinel&3Core&8] &7");
    }

    /**
     * Server-wide default language (console messages, and any player who
     * hasn't picked their own via {@code /ac language <code>}). Accepts a
     * short ISO code ('en') or full bundle name ('en_US') - resolution of
     * either form is owned by {@link com.skripted.sentinelcore.language.LanguageManager}.
     */
    public String defaultLanguage() {
        return this.configuration.getString("settings.language", "en");
    }

    // ---- Violation file logging (see com.skripted.sentinelcore.logging.ViolationFileLogger) ----

    public boolean violationLogEnabled() {
        return this.configuration.getBoolean("logging.enabled", true);
    }

    public String violationLogDirectory() {
        return this.configuration.getString("logging.directory", "logs");
    }

    // ---- Adaptive calibration (see com.skripted.sentinelcore.calibration) ----

    public boolean calibrationEnabled() {
        return this.configuration.getBoolean("calibration.enabled", true);
    }

    public int calibrationIntervalTicks() {
        return this.configuration.getInt("calibration.interval-ticks", 36_000);
    }

    /**
     * Duration (in ticks) of a single player's ACTIVE calibration session
     * (started via /ac calibrate), as opposed to {@link #calibrationIntervalTicks()}
     * which only governs the background population-baseline recalibration cycle.
     * Previously hardcoded to 72,000 (1 hour) in ActiveCalibrationManager.
     */
    public int activeCalibrationSessionDurationTicks() {
        return this.configuration.getInt("active-calibration.session-duration-ticks", 72_000);
    }

    public int calibrationPopulationWindowSize() {
        return this.configuration.getInt("calibration.population-window-size", 4_000);
    }

    public int calibrationMinSamples() {
        return this.configuration.getInt("calibration.min-samples", 300);
    }

    public int calibrationMinDistinctPlayers() {
        return this.configuration.getInt("calibration.min-distinct-players", 8);
    }

    public double calibrationUpperPercentile() {
        return this.configuration.getDouble("calibration.upper-percentile", 99.0D);
    }

    public double calibrationLowerPercentile() {
        return this.configuration.getDouble("calibration.lower-percentile", 1.0D);
    }

    public double calibrationSafetyFactor() {
        return this.configuration.getDouble("calibration.safety-factor", 1.10D);
    }

    public double calibrationMaxStepPerCycle() {
        return this.configuration.getDouble("calibration.max-step-per-cycle", 0.03D);
    }

    public double calibrationMinChangeThreshold() {
        return this.configuration.getDouble("calibration.min-change-threshold", 0.005D);
    }

    public double calibrationMinMultiplier(CalibrationKey key) {
        return this.configuration.getDouble("calibration.bounds." + key.id() + ".min", key.defaultMinMultiplier());
    }

    public double calibrationMaxMultiplier(CalibrationKey key) {
        return this.configuration.getDouble("calibration.bounds." + key.id() + ".max", key.defaultMaxMultiplier());
    }

    public double calibrationHardMinMultiplier() {
        return this.configuration.getDouble("calibration.hard-min-multiplier", 0.70D);
    }

    public double calibrationHardMaxMultiplier() {
        return this.configuration.getDouble("calibration.hard-max-multiplier", 1.40D);
    }

    public long calibrationMinSessionMillis() {
        return this.configuration.getLong("calibration.min-session-ms", 300_000L);
    }

    public long calibrationSuspicionLookbackMillis() {
        return this.configuration.getLong("calibration.suspicion-lookback-ms", 900_000L);
    }

    /**
     * Samples older than this are dropped from the population window during
     * recalibration instead of only being evicted by ring-buffer capacity.
     * Without this, a low-population server can keep multi-day-old samples
     * (from a since-changed server state, patch, or a player who is no longer
     * representative) influencing today's thresholds indefinitely.
     */
    public long calibrationSampleMaxAgeMillis() {
        return this.configuration.getLong("calibration.sample-max-age-ms", 21_600_000L);
    }

    // ---- knockback (anti-KB-cancel) ----

    /**
     * How many post-sync ticks of realized movement are accumulated before the
     * knockback check evaluates recoil (the "Physics Window"). 1-3 per the
     * detection design; higher catches slower/partial negation but is more
     * exposed to unrelated movement (strafing, further hits) during the window.
     */
    public int knockbackSyncWindowTicks() {
        return Math.max(1, Math.min(3, this.configuration.getInt("checks.knockback.sync-window-ticks", 3)));
    }

    /**
     * How long to wait for the sync round-trip (PacketEvents ping/pong echo) before
     * giving up on a pending knockback and discarding it unmeasured, rather than
     * risk opening the window against packets that were already in flight.
     */
    public long knockbackSyncTimeoutMillis() {
        return this.configuration.getLong("checks.knockback.sync-timeout-ms", 300L);
    }

    /** Knockback below this horizontal magnitude is ignored entirely (not worth measuring). */
    public double knockbackMinExpectedHorizontal() {
        return this.configuration.getDouble("checks.knockback.min-expected-horizontal", 0.05D);
    }

    /**
     * Fraction of expected recoil a legitimate client is allowed to lose to ping,
     * friction, and prediction-reconciliation noise before it counts as evidence.
     * E.g. 0.20 permits down to 80% realized recoil with zero evidence.
     */
    public double knockbackTolerance() {
        return this.configuration.getDouble("checks.knockback.tolerance", 0.20D);
    }

    /** Evidence awarded for a fully-negated (0% recoil) knockback; scales down linearly to 0 at the tolerance line. */
    public double knockbackFullNegationEvidence() {
        return this.configuration.getDouble("checks.knockback.full-negation-evidence", 3.0D);
    }

    /**
     * How recently the player must have taken an ENTITY_ATTACK hit for a subsequent
     * {@code PlayerVelocityEvent} to be treated as combat knockback (as opposed to an
     * explosion, ender pearl, elytra boost, or other plugin-driven velocity change).
     */
    public long knockbackCombatCorrelationWindowMillis() {
        return this.configuration.getLong("checks.knockback.combat-correlation-window-ms", 150L);
    }

    /** Ping above this at window-close bypasses the check — too much travel-time uncertainty to trust the sample. */
    public int knockbackMaxSafePingMillis() {
        return Math.max(0, this.configuration.getInt("checks.knockback.max-safe-ping-ms", 300));
    }

    /** Ping swing between registration and window-close above this bypasses the check (connection jitter/spike). */
    public int knockbackMaxPingJitterMillis() {
        return Math.max(0, this.configuration.getInt("checks.knockback.max-ping-jitter-ms", 150));
    }

    /**
     * When true (and not in passive mode), a confirmed knockback-cancel flag re-applies
     * the missing recoil directly via {@code Player#setVelocity}, instead of only
     * reporting/punishing — corrects the physics outcome without a visible teleport.
     */
    public boolean knockbackCorrectVelocity() {
        return this.configuration.getBoolean("checks.knockback.correct-velocity", true);
    }

    public double knockbackCancelConfidence() {
        return this.configuration.contains("checks.knockback.cancel-confidence")
                ? this.configuration.getDouble("checks.knockback.cancel-confidence", 0.90D) : this.actionConfidence();
    }

    public double knockbackCancelViolations() {
        return this.configuration.contains("checks.knockback.cancel-violations")
                ? this.configuration.getDouble("checks.knockback.cancel-violations", 4.0D) : this.actionViolations();
    }

    public double knockbackAlertConfidence() {
        return this.configuration.contains("checks.knockback.alert-confidence")
                ? this.configuration.getDouble("checks.knockback.alert-confidence", 0.94D) : this.actionConfidence();
    }

    public double knockbackAlertViolations() {
        return this.configuration.contains("checks.knockback.alert-violations")
                ? this.configuration.getDouble("checks.knockback.alert-violations", 6.0D) : this.actionViolations();
    }

    public int knockbackMinConsecutiveFlags() {
        return Math.max(1, this.configuration.getInt("checks.knockback.min-consecutive-flags", 2));
    }

    public long knockbackConsecutiveWindowMillis() {
        return this.configuration.getLong("checks.knockback.consecutive-window-ms", 1_500L);
    }

    public int calibrationPlayerMinSamples() {
        return this.configuration.getInt("calibration.player.min-samples", 200);
    }

    public double calibrationPlayerMinMultiplier() {
        return this.configuration.getDouble("calibration.player.min-multiplier", 0.93D);
    }

    public double calibrationPlayerMaxMultiplier() {
        return this.configuration.getDouble("calibration.player.max-multiplier", 1.07D);
    }

    public double calibrationPlayerMaxStepPerCycle() {
        return this.configuration.getDouble("calibration.player.max-step-per-cycle", 0.015D);
    }
}