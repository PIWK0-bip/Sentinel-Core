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
        this.cachedReachBase = this.configuration.getDouble("checks.reach.base-reach", 3.05D);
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
        validateRange("checks.vertical-motion.maximum-ascent-per-tick", 0.62D, 0.42D, 3.0D);
        validateRange("checks.vertical-motion.evidence-scale", 2.5D, 0.1D, 20.0D);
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
        validateRange("calibration.interval-ticks", 36_000.0D, 1_200.0D, 720_000.0D);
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

    public double verticalMaximumAscentPerTick() {
        return this.configuration.getDouble("checks.vertical-motion.maximum-ascent-per-tick", 0.62D);
    }

    public double verticalEvidenceScale() {
        return this.configuration.getDouble("checks.vertical-motion.evidence-scale", 2.5D);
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

    // ---- Adaptive calibration (see com.skripted.sentinelcore.calibration) ----

    public boolean calibrationEnabled() {
        return this.configuration.getBoolean("calibration.enabled", true);
    }

    public int calibrationIntervalTicks() {
        return this.configuration.getInt("calibration.interval-ticks", 36_000);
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