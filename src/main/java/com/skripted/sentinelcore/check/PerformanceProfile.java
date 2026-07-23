package com.skripted.sentinelcore.check;

import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.profile.PlayerProfile;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.logging.Logger;

/**
 * Resolves the active anti-cheat execution budget from configuration and live
 * server health. It is intentionally main-thread confined because its callers
 * operate on mutable player profiles and Bukkit-owned state.
 */
public final class PerformanceProfile {
    private final ConfigManager configManager;
    private final Logger logger;
    private PerformanceMode configuredMode;
    private PerformanceMode activeMode;
    private boolean pressureApplied;
    private double executionPressure;

    public PerformanceProfile(JavaPlugin plugin, ConfigManager configManager) {
        this.configManager = configManager;
        this.logger = plugin.getLogger();
        reload();
    }

    public void reload() {
        this.configuredMode = PerformanceMode.fromConfig(this.configManager.performanceMode());
        this.activeMode = this.configuredMode;
        this.pressureApplied = false;
        this.executionPressure = 1.0D;
    }

    /**
     * Updates adaptive throttling from a single tick's authoritative server
     * metrics. It logs only on state transitions to avoid console pressure.
     *
     * @param tps current one-minute server TPS
     * @param onlinePlayers current online player count
     */
    public void update(double tps, int onlinePlayers) {
        double boundedTps = Math.max(0.0D, Math.min(20.0D, tps));
        double tpsPressure = Math.max(0.0D, (20.0D - boundedTps) / Math.max(0.1D, 20.0D - this.configManager.minimumTps()));
        double playerPressure = Math.max(0.0D, onlinePlayers / (double) this.configManager.adaptivePlayerThreshold() - 1.0D);
        this.executionPressure = 1.0D + Math.min(3.0D, Math.max(tpsPressure, playerPressure) * 3.0D);
        boolean underPressure = this.executionPressure > 1.25D;
        PerformanceMode resolvedMode = underPressure ? this.configuredMode.lower() : this.configuredMode;

        if (resolvedMode == this.activeMode && underPressure == this.pressureApplied) {
            return;
        }

        this.activeMode = resolvedMode;
        this.pressureApplied = underPressure;
        if (underPressure) {
            this.logger.warning("SentinelCore reduced its performance profile to " + resolvedMode.name().toLowerCase()
                    + " due to live server pressure (TPS=" + String.format("%.2f", tps)
                    + ", players=" + onlinePlayers + ").");
            return;
        }

        this.logger.info("SentinelCore restored its performance profile to "
                + resolvedMode.name().toLowerCase() + ".");
    }

    public boolean shouldRun(CheckStage stage, PlayerProfile profile, long now) {
        if (stage != CheckStage.EXPENSIVE) {
            return true;
        }

        boolean suspicious = profile.hasRecentSuspicion(now, this.configManager.expensiveCheckEscalationWindowMillis());
        int samplingRate = suspicious ? this.samplingRate() : Math.max(4, this.samplingRate() * 2);
        return profile.advanceExpensiveSampling(samplingRate);
    }

    public boolean crossCorrelationEnabled() {
        return !this.configManager.performanceDisableCrossCorrelation(this.activeMode);
    }

    public boolean behavioralFingerprintingEnabled() {
        return this.activeMode == PerformanceMode.ULTRA && this.configManager.performanceBehavioralFingerprinting();
    }

    public boolean featureLoggingEnabled() {
        return this.activeMode == PerformanceMode.ULTRA && this.configManager.performanceFeatureLogging();
    }

    public boolean replayBufferEnabled() {
        return this.activeMode == PerformanceMode.ULTRA && this.configManager.performanceReplayBufferEnabled();
    }

    public PerformanceMode configuredMode() {
        return this.configuredMode;
    }

    public PerformanceMode activeMode() {
        return this.activeMode;
    }

    private int samplingRate() {
        return Math.max(1, (int) Math.ceil(this.configManager.performanceTickSamplingRate(this.activeMode) * this.executionPressure));
    }
}