package com.skripted.sentinelcore.calibration;

import com.skripted.sentinelcore.config.ConfigManager;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Adaptively widens or narrows a small set of detection thresholds using
 * population statistics gathered from many players, plus a tightly-bounded
 * per-player nudge for long-term false-positive reduction.
 *
 * <p>Design constraints this class enforces on purpose:</p>
 * <ul>
 *   <li><b>Never a single session.</b> Global adjustments require samples from
 *   at least {@code calibration.min-distinct-players} distinct players, not
 *   just a high sample count from one connection.</li>
 *   <li><b>Never the admin config file.</b> Adjustments live in a separate
 *   {@code calibration.yml} overlay; {@code config.yml} is untouched and stays
 *   the source of truth an admin can always fall back to.</li>
 *   <li><b>Hard clamps everywhere.</b> Both the global and per-player
 *   multipliers are bounded (config-overridable, but with sane defaults), and
 *   the combined multiplier is clamped again by a hard floor/ceiling that
 *   ignores per-key config entirely.</li>
 *   <li><b>Small, smoothed steps.</b> Each recalculation cycle can move a
 *   multiplier by at most {@code max-step-per-cycle}, so a burst of unusual
 *   samples cannot swing a threshold in one jump.</li>
 *   <li><b>Fully audited.</b> Every change — global or per-player — is written
 *   to {@link CalibrationAuditLog} with the evidence that justified it.</li>
 *   <li><b>Only "clean" samples count.</b> Callers are expected to only record
 *   a sample when the contributing player currently shows no recent
 *   suspicion from any check (see {@code hasRecentSuspicion}), so a cheater's
 *   own data cannot be used to loosen the thresholds that would catch them.</li>
 * </ul>
 */
public final class GlobalCalibrationService {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final CalibrationAuditLog auditLog;
    private final Logger logger;
    private final File overlayFile;

    private final Map<CalibrationKey, PopulationWindow> populations = new EnumMap<>(CalibrationKey.class);
    private final Map<CalibrationKey, Double> globalMultipliers = new ConcurrentHashMap<>();
    private final Map<CalibrationKey, Map<UUID, PlayerBaseline>> playerBaselines = new EnumMap<>(CalibrationKey.class);

    public GlobalCalibrationService(JavaPlugin plugin, ConfigManager configManager, CalibrationAuditLog auditLog) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.auditLog = auditLog;
        this.logger = plugin.getLogger();
        this.overlayFile = new File(plugin.getDataFolder(), "calibration.yml");

        for (CalibrationKey key : CalibrationKey.values()) {
            this.populations.put(key, new PopulationWindow(configManager.calibrationPopulationWindowSize()));
            this.playerBaselines.put(key, new ConcurrentHashMap<>());
            this.globalMultipliers.put(key, 1.0D);
        }
        loadOverlay();
    }

    /**
     * Records one observation for a calibratable metric. Only stored when
     * calibration is enabled and the caller has determined the sample is
     * eligible (player not currently suspicious, session old enough, not
     * exempt/bypassed).
     */
    public void recordSample(CalibrationKey key, UUID playerId, double value, boolean eligible) {
        if (!this.configManager.calibrationEnabled() || !eligible || playerId == null) {
            return;
        }
        this.populations.get(key).add(playerId, value);
    }

    /**
     * Returns the combined, hard-clamped multiplier to apply on top of the
     * admin-configured base value for a given key and (optionally) player.
     */
    public double multiplier(CalibrationKey key, UUID playerId) {
        double global = this.globalMultipliers.getOrDefault(key, 1.0D);
        double playerFactor = 1.0D;
        if (playerId != null) {
            PlayerBaseline baseline = this.playerBaselines.get(key).get(playerId);
            if (baseline != null) {
                playerFactor = baseline.multiplier();
            }
        }
        double combined = global * playerFactor;
        double hardMin = this.configManager.calibrationHardMinMultiplier();
        double hardMax = this.configManager.calibrationHardMaxMultiplier();
        return clamp(combined, hardMin, hardMax);
    }

    /**
     * Runs one recalibration cycle across every key. Intended to be called
     * from a low-frequency repeating task (default: every 30 minutes), never
     * from the hot packet-handling path.
     */
    public void recalculate() {
        if (!this.configManager.calibrationEnabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        long maxAge = this.configManager.calibrationSampleMaxAgeMillis();
        for (PopulationWindow window : this.populations.values()) {
            window.purgeExpired(now, maxAge);
        }
        boolean changed = false;
        for (CalibrationKey key : CalibrationKey.values()) {
            changed |= recalculateGlobal(key);
            changed |= recalculatePlayers(key);
        }
        if (changed) {
            saveOverlay();
        }
    }

    public Map<String, Double> snapshot() {
        Map<String, Double> out = new LinkedHashMap<>();
        for (CalibrationKey key : CalibrationKey.values()) {
            out.put(key.id(), this.globalMultipliers.getOrDefault(key, 1.0D));
        }
        return out;
    }

    public java.util.List<String> recentAudit() {
        return this.auditLog.recent();
    }

    /**
     * Clears every learned adjustment (global and per-player) and returns to
     * the admin-configured baseline. Does not touch config.yml.
     */
    public void reset(String requestedBy) {
        for (CalibrationKey key : CalibrationKey.values()) {
            this.globalMultipliers.put(key, 1.0D);
            this.playerBaselines.get(key).clear();
            this.populations.get(key).clear();
        }
        saveOverlay();
        this.auditLog.record("RESET all calibration multipliers to 1.0 (requested by " + requestedBy + ")");
    }

    /**
     * Flushes the current overlay to disk. Safe to call from onDisable.
     */
    public void persist() {
        saveOverlay();
    }

    private boolean recalculateGlobal(CalibrationKey key) {
        PopulationWindow window = this.populations.get(key);
        int minSamples = this.configManager.calibrationMinSamples();
        int minDistinctPlayers = this.configManager.calibrationMinDistinctPlayers();
        if (window.size() < minSamples || window.distinctPlayers() < minDistinctPlayers) {
            return false;
        }

        double percentile = key.isUpperBound() ? this.configManager.calibrationUpperPercentile()
                : this.configManager.calibrationLowerPercentile();
        double observed = window.percentile(percentile);
        double baseValue = baseConfigValue(key);
        if (!Double.isFinite(observed) || observed <= 0.0D || baseValue <= 0.0D) {
            return false;
        }

        double safety = this.configManager.calibrationSafetyFactor();
        double rawTarget = key.isUpperBound() ? (observed * safety) / baseValue : (observed / safety) / baseValue;

        double minMultiplier = this.configManager.calibrationMinMultiplier(key);
        double maxMultiplier = this.configManager.calibrationMaxMultiplier(key);
        double target = clamp(rawTarget, minMultiplier, maxMultiplier);

        double current = this.globalMultipliers.getOrDefault(key, 1.0D);
        double maxStep = this.configManager.calibrationMaxStepPerCycle();
        double next = clamp(current + clamp(target - current, -maxStep, maxStep), minMultiplier, maxMultiplier);

        if (Math.abs(next - current) < this.configManager.calibrationMinChangeThreshold()) {
            return false;
        }

        this.globalMultipliers.put(key, next);
        this.auditLog.record(String.format(Locale.ROOT,
                "GLOBAL %s: %.4f -> %.4f (samples=%d, distinct_players=%d, p%.1f=%.4f, base=%.4f, target=%.4f)",
                key.id(), current, next, window.size(), window.distinctPlayers(), percentile, observed, baseValue, target));
        return true;
    }

    private boolean recalculatePlayers(CalibrationKey key) {
        PopulationWindow window = this.populations.get(key);
        int minPlayerSamples = this.configManager.calibrationPlayerMinSamples();
        double playerMin = this.configManager.calibrationPlayerMinMultiplier();
        double playerMax = this.configManager.calibrationPlayerMaxMultiplier();
        double playerMaxStep = this.configManager.calibrationPlayerMaxStepPerCycle();
        double effectiveBase = baseConfigValue(key) * this.globalMultipliers.getOrDefault(key, 1.0D);
        if (effectiveBase <= 0.0D) {
            return false;
        }

        boolean changed = false;
        Map<UUID, PlayerBaseline> baselines = this.playerBaselines.get(key);
        for (UUID owner : window.distinctOwners()) {
            int sampleCount = window.samplesFor(owner);
            if (sampleCount < minPlayerSamples) {
                continue;
            }

            double[] values = window.valuesFor(owner);
            double observed = percentileOf(values, key.isUpperBound()
                    ? this.configManager.calibrationUpperPercentile() : this.configManager.calibrationLowerPercentile());
            if (!Double.isFinite(observed) || observed <= 0.0D) {
                continue;
            }

            double safety = this.configManager.calibrationSafetyFactor();
            double rawTarget = key.isUpperBound() ? (observed * safety) / effectiveBase : (observed / safety) / effectiveBase;
            double target = clamp(rawTarget, playerMin, playerMax);

            PlayerBaseline baseline = baselines.computeIfAbsent(owner, ignored -> new PlayerBaseline());
            double current = baseline.multiplier();
            double next = clamp(current + clamp(target - current, -playerMaxStep, playerMaxStep), playerMin, playerMax);

            if (Math.abs(next - current) < this.configManager.calibrationMinChangeThreshold()) {
                continue;
            }

            baseline.update(next, System.currentTimeMillis(), sampleCount);
            changed = true;
            this.auditLog.record(String.format(Locale.ROOT,
                    "PLAYER %s %s: %.4f -> %.4f (samples=%d)",
                    owner, key.id(), current, next, sampleCount));
        }
        return changed;
    }

    private double baseConfigValue(CalibrationKey key) {
        return switch (key) {
            case CLICK_MAX_CPS -> this.configManager.clickMaximumCps();
            case CLICK_MIN_VARIANCE -> this.configManager.clickMinimumVariance();
            case ROTATION_MAX_YAW_DELTA -> this.configManager.rotationMaximumYawDelta();
            case ROTATION_MAX_PITCH_DELTA -> this.configManager.rotationMaximumPitchDelta();
        };
    }

    private static double percentileOf(double[] values, double p) {
        if (values.length == 0) {
            return Double.NaN;
        }
        double[] copy = values.clone();
        java.util.Arrays.sort(copy);
        double bounded = Math.max(0.0D, Math.min(100.0D, p));
        int rank = (int) Math.ceil(bounded / 100.0D * copy.length) - 1;
        return copy[Math.max(0, Math.min(copy.length - 1, rank))];
    }

    private static double clamp(double value, double min, double max) {
        double lower = Math.min(min, max);
        double upper = Math.max(min, max);
        return Math.max(lower, Math.min(upper, value));
    }

    private void loadOverlay() {
        if (!this.overlayFile.exists()) {
            return;
        }
        FileConfiguration yaml = YamlConfiguration.loadConfiguration(this.overlayFile);
        for (CalibrationKey key : CalibrationKey.values()) {
            String path = "multipliers." + key.id();
            if (!yaml.contains(path)) {
                continue;
            }
            double value = yaml.getDouble(path, 1.0D);
            double min = this.configManager.calibrationMinMultiplier(key);
            double max = this.configManager.calibrationMaxMultiplier(key);
            this.globalMultipliers.put(key, clamp(value, min, max));
        }
    }

    private synchronized void saveOverlay() {
        FileConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<CalibrationKey, Double> entry : this.globalMultipliers.entrySet()) {
            yaml.set("multipliers." + entry.getKey().id(), entry.getValue());
        }
        yaml.set("last-saved", java.time.Instant.now().toString());
        try {
            yaml.save(this.overlayFile);
        } catch (IOException exception) {
            this.logger.warning("Unable to save SentinelCore calibration.yml: " + exception.getMessage());
        }
    }
}
