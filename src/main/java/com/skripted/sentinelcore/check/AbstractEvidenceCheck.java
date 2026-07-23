package com.skripted.sentinelcore.check;

import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.punishment.PunishmentService;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implements common decaying confidence, violation, reward, and enforcement behavior.
 */
public abstract class AbstractEvidenceCheck implements AntiCheatCheck {
    private final String id;
    protected final ConfigManager configManager;
    private final Map<UUID, EvidenceState> states = new ConcurrentHashMap<>();
    private PunishmentService punishmentService;
    private ViolationPipeline violationPipeline = ViolationPipeline.noop();
    private boolean enabled;

    protected AbstractEvidenceCheck(String id, ConfigManager configManager) {
        this.id = id;
        this.configManager = configManager;
    }

    public void setPunishmentService(PunishmentService punishmentService) {
        this.punishmentService = punishmentService;
    }

    public void setViolationPipeline(ViolationPipeline violationPipeline) {
        this.violationPipeline = violationPipeline == null ? ViolationPipeline.noop() : violationPipeline;
    }

    @Override
    public String id() {
        return this.id;
    }

    @Override
    public void enable() {
        this.enabled = this.configManager.isCheckEnabled(this.id);
    }

    public void reload() {
        this.enabled = this.configManager.isCheckEnabled(this.id);
        this.states.values().forEach(EvidenceState::resetLastUpdated);
    }

    @Override
    public void disable() {
        this.enabled = false;
        this.states.clear();
    }

    @Override
    public CheckOutcome handle(PlayerContext context, CheckSample sample) {
        if (!this.enabled || context.exempt() || context.profile().isCheckDisabled(this.id) || !supports(sample)) {
            return CheckOutcome.pass(this.id);
        }

        EvidenceState state = this.states.computeIfAbsent(context.player().getUniqueId(), ignored -> new EvidenceState());
        state.decay(sample.timestamp(), this.configManager.violationDecayPerSecond(), this.configManager.bufferDecayPerSecond(), this.configManager.confidenceDecayPerSecond(), this.configManager.longTermRiskDecayPerHour());

        CheckOutcome outcome = evaluate(context, sample);
        if (outcome.evidence() <= 0.0D) {
            state.reward(this.configManager.rewardBuffer(), this.configManager.rewardViolations(), this.configManager.rewardConfidence());
            return outcome;
        }

        state.flag(outcome.evidence(), sample.timestamp(), this.configManager.maximumBuffer(), this.configManager.maximumViolations(), this.configManager.confidenceGainScale(), consecutiveWindowMillis());
        boolean qualifiedForCancel = state.effectiveConfidence() >= cancelConfidence()
                && state.getViolations() >= cancelViolations()
                && state.hasConsecutiveFlags(minConsecutiveFlags());
        boolean qualifiedForAlert = state.effectiveConfidence() >= alertConfidence()
                && state.getViolations() >= alertViolations();
        boolean reportable = qualifiedForAlert && outcome.reportable();
        boolean cancelAction = qualifiedForCancel && outcome.cancelAction();
        CheckOutcome resolved = new CheckOutcome(this.id, outcome.evidence(), reportable, cancelAction, outcome.detail());
        this.violationPipeline.accept(new ViolationRecord(
                this.id,
                context.player().getUniqueId(),
                sample.timestamp(),
                outcome.evidence(),
                state.effectiveConfidence(),
                state.getViolations(),
                state.getBuffer(),
                reportable,
                cancelAction,
                outcome.detail()
        ));
        if (reportable && state.tryReport(sample.timestamp(), this.configManager.alertCooldownMillis())) {
            int suppressed = state.consumeSuppressedReports();
            punish(context.player(), resolved, state, suppressed);
        }
        return resolved;
    }

    protected double cancelConfidence() {
        return this.configManager.actionConfidence();
    }

    protected double cancelViolations() {
        return this.configManager.actionViolations();
    }

    protected double alertConfidence() {
        return this.configManager.actionConfidence();
    }

    protected double alertViolations() {
        return this.configManager.actionViolations();
    }

    protected int minConsecutiveFlags() {
        return 1;
    }

    protected long consecutiveWindowMillis() {
        return this.configManager.movementConsecutiveWindowMillis();
    }

    protected abstract boolean supports(CheckSample sample);

    /**
     * Evaluates the supplied data and returns normalized evidence without mutating shared state.
     *
     * @param context current player context
     * @param sample event-derived observation
     * @return detection outcome
     */
    protected abstract CheckOutcome evaluate(PlayerContext context, CheckSample sample);

    @Override
    public void reward(Player player) {
        EvidenceState state = this.states.get(player.getUniqueId());
        if (state != null) {
            state.reward(this.configManager.rewardBuffer(), this.configManager.rewardViolations(), this.configManager.rewardConfidence());
        }
    }

    private void punish(Player player, CheckOutcome outcome, EvidenceState state, int suppressedReports) {
        if (this.punishmentService != null) {
            this.punishmentService.handle(player, outcome, state.getViolations(), state.getConfidence(), suppressedReports);
        }
    }

    private void punish(Player player, CheckOutcome outcome, EvidenceState state) {
        punish(player, outcome, state, 0);
    }

    @Override
    public void punish(Player player, CheckOutcome outcome) {
        EvidenceState state = this.states.get(player.getUniqueId());
        if (state != null) {
            punish(player, outcome, state);
        }
    }

    @Override
    public double violations(Player player) {
        EvidenceState state = this.states.get(player.getUniqueId());
        return state == null ? 0.0D : state.getViolations();
    }

    @Override
    public void decay(Player player) {
        EvidenceState state = this.states.get(player.getUniqueId());
        if (state != null) {
            state.decay(System.currentTimeMillis(), this.configManager.violationDecayPerSecond(), this.configManager.bufferDecayPerSecond(), this.configManager.confidenceDecayPerSecond(), this.configManager.longTermRiskDecayPerHour());
        }
    }

    public void reset(Player player) {
        this.states.remove(player.getUniqueId());
    }

    public void setViolations(Player player, double violations) {
        EvidenceState state = this.states.computeIfAbsent(player.getUniqueId(), ignored -> new EvidenceState());
        state.setViolations(violations);
    }

    @Override
    public void removePlayer(UUID playerId) {
        this.states.remove(playerId);
    }

    @Override
    public void retainPlayers(Set<UUID> onlinePlayerIds) {
        this.states.keySet().removeIf(playerId -> !onlinePlayerIds.contains(playerId));
    }
}