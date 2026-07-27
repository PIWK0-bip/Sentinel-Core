package com.skripted.sentinelcore.check;

import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.profile.PlayerManager;
import com.skripted.sentinelcore.profile.PlayerProfile;
import com.skripted.sentinelcore.profile.ProfileManager;
import com.skripted.sentinelcore.punishment.PunishmentService;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Coordinates check lifecycle, dispatch, and aggregate enforcement decisions.
 */
public final class CheckRegistry {
    private final ConfigManager configManager;
    private final ProfileManager profileManager;
    private final PunishmentService punishmentService;
    private final PerformanceProfile performanceProfile;
    private final CheckProfiler checkProfiler;
    private final ViolationLedger violationLedger = new ViolationLedger(2_048);
    private final ViolationPipeline fileLogger;
    private final List<AbstractEvidenceCheck> checks = new ArrayList<>();

    // Cached server-wide performance sample, refreshed at most twice a second instead of
    // on every dispatch() call (which happens 4-5x per single player movement, for every
    // online player) - TPS/online-count don't need per-event freshness for this purpose,
    // and recomputing them that often was pure waste on low-spec servers.
    private static final long PERFORMANCE_SAMPLE_INTERVAL_MILLIS = 500L;
    private volatile long lastPerformanceSampleAtMillis = 0L;
    private volatile double lastSampledTps = 20.0D;

    public CheckRegistry(ConfigManager configManager, ProfileManager profileManager, PunishmentService punishmentService, PerformanceProfile performanceProfile, CheckProfiler checkProfiler) {
        this(configManager, profileManager, punishmentService, performanceProfile, checkProfiler, null);
    }

    public CheckRegistry(ConfigManager configManager, ProfileManager profileManager, PunishmentService punishmentService, PerformanceProfile performanceProfile, CheckProfiler checkProfiler, ViolationPipeline fileLogger) {
        this.configManager = configManager;
        this.profileManager = profileManager;
        this.punishmentService = punishmentService;
        this.performanceProfile = performanceProfile;
        this.checkProfiler = checkProfiler;
        this.fileLogger = fileLogger;
    }

    public void register(AbstractEvidenceCheck check) {
        check.setPunishmentService(this.punishmentService);
        check.setViolationPipeline(this.fileLogger == null
                ? this.violationLedger
                : record -> {
                    this.violationLedger.accept(record);
                    this.fileLogger.accept(record);
                });
        this.checks.add(check);
    }

    public void enable() {
        this.checks.forEach(AbstractEvidenceCheck::enable);
    }

    public void disable() {
        this.checks.forEach(AbstractEvidenceCheck::disable);
    }

    public void reload() {
        this.checks.forEach(AbstractEvidenceCheck::reload);
    }

    public void removePlayer(java.util.UUID playerId) {
        this.checks.forEach(check -> check.removePlayer(playerId));
        this.punishmentService.removePlayer(playerId);
    }

    /**
     * Rewards every check for the given player, pulling back down whatever evidence/violation
     * buffer may have just been recorded (e.g. by an attack or rotation-carrying packet that
     * arrived a moment before the movement packet which revealed a lag/timeout burst). This is
     * a dampening reaction, not a hard reset - it reuses each check's existing legitimate-
     * behavior reward path rather than deleting history outright.
     */
    public void dampenAfterNetworkInstability(Player player) {
        this.checks.forEach(check -> check.reward(player));
    }

    public void retainPlayers(Set<java.util.UUID> onlinePlayerIds) {
        this.checks.forEach(check -> check.retainPlayers(onlinePlayerIds));
    }

    /**
     * Sends an observation only to checks capable of evaluating its sample type.
     *
     * @param player player being evaluated
     * @param sample observation to dispatch
     * @return true when consistently accumulated evidence requires cancellation
     */
    public boolean dispatch(Player player, CheckSample sample) {
        var profile = this.profileManager.getOrCreate(player.getUniqueId());
        double tps = sampledTps();
        boolean exempt = profile.isExempt()
                || profile.isBypass()
                || player.hasPermission(this.configManager.bypassPermission())
                || player.getGameMode() == org.bukkit.GameMode.SPECTATOR
                || player.getGameMode() == org.bukkit.GameMode.CREATIVE;

        PlayerContext context = new PlayerContext(player, profile, tps, exempt);
        boolean cancel = false;
        for (CheckStage stage : CheckStage.values()) {
            for (AbstractEvidenceCheck check : this.checks) {
                if (check.stage() != stage || !this.performanceProfile.shouldRun(stage, profile, sample.timestamp())) {
                    continue;
                }
                long startedAt = System.nanoTime();
                CheckOutcome outcome = check.handle(context, sample);
                this.checkProfiler.record(check.id(), System.nanoTime() - startedAt);
                if (outcome.evidence() > 0.0D) {
                    profile.markSuspicious(sample.timestamp(), this.configManager.expensiveCheckEscalationWindowMillis());
                }
                cancel |= outcome.cancelAction();
            }
            if (cancel) {
                return true;
            }
        }
        return false;
    }

    public CheckProfiler checkProfiler() {
        return this.checkProfiler;
    }

    /** Resamples TPS/online-count and feeds {@link PerformanceProfile} at most twice a second. */
    private double sampledTps() {
        long now = System.currentTimeMillis();
        if (now - this.lastPerformanceSampleAtMillis >= PERFORMANCE_SAMPLE_INTERVAL_MILLIS) {
            this.lastSampledTps = PlayerManager.currentTps();
            this.performanceProfile.update(this.lastSampledTps, org.bukkit.Bukkit.getOnlinePlayers().size());
            this.lastPerformanceSampleAtMillis = now;
        }
        return this.lastSampledTps;
    }

    public ViolationLedger violationLedger() {
        return this.violationLedger;
    }

    public boolean shouldEvaluateExpensive(PlayerProfile profile, long now) {
        return this.performanceProfile.shouldRun(CheckStage.EXPENSIVE, profile, now);
    }

    public void resetViolations(Player player) {
        this.checks.forEach(check -> check.reset(player));
    }

    public void setViolations(Player player, double violations) {
        this.checks.forEach(check -> check.setViolations(player, violations));
    }

    public double totalViolations(Player player) {
        return this.checks.stream().mapToDouble(check -> check.violations(player)).sum();
    }

    public Collection<AbstractEvidenceCheck> checks() {
        return List.copyOf(this.checks);
    }

    public AbstractEvidenceCheck find(String id) {
        return this.checks.stream()
                .filter(check -> check.id().equalsIgnoreCase(id))
                .findFirst()
                .orElse(null);
    }
}