package com.skripted.sentinelcore.profile;

import lombok.Getter;
import org.bukkit.util.Vector;

import java.util.Set;
import java.util.UUID;

/**
 * Main-thread player session state used by checks. Histories are fixed-size
 * primitive windows so an active player has a stable memory footprint.
 */
@Getter
public final class PlayerProfile {
    private static final int MOVEMENT_HISTORY_CAPACITY = 120;
    private static final int CLICK_HISTORY_CAPACITY = 120;
    private static final int LONG_TERM_CLICK_HISTORY_CAPACITY = 512;
    private static final int COMBAT_HISTORY_CAPACITY = 120;
    private static final int ROTATION_HISTORY_CAPACITY = 160;
    private static final int TIMER_HISTORY_CAPACITY = 40;

    private final UUID uniqueId;
    private final long sessionStartMillis = System.currentTimeMillis();
    private final NumericWindow movementRatios = new NumericWindow(MOVEMENT_HISTORY_CAPACITY);
    private final NumericWindow clickIntervals = new NumericWindow(CLICK_HISTORY_CAPACITY);
    private final NumericWindow longTermClickIntervals = new NumericWindow(LONG_TERM_CLICK_HISTORY_CAPACITY);
    private final NumericWindow reachDistances = new NumericWindow(COMBAT_HISTORY_CAPACITY);
    private final NumericWindow rotationYawDeltas = new NumericWindow(ROTATION_HISTORY_CAPACITY);
    private final NumericWindow rotationPitchDeltas = new NumericWindow(ROTATION_HISTORY_CAPACITY);
    private final NumericWindow timerRatios = new NumericWindow(TIMER_HISTORY_CAPACITY);
    private final Set<String> disabledChecks = new java.util.HashSet<>();

    private boolean alertsEnabled;
    private boolean debugEnabled;
    private boolean bypass;
    private long exemptUntilMillis;
    private long lastMovementMillis;
    private long lastClickMillis;
    private long lastCombatMillis;
    private long lastSuspiciousMillis;
    private long lastRubberbandMillis;
    private long velocityRecordedMillis;
    private double serverHorizontalVelocity;
    private double serverVerticalVelocity;
    private double blinkViolations;
    private int expensiveSamplingCounter;
    private double fallDistance;
    private long lastDamageMillis;
    private String lastDamageCause;
    private long secondLastDamageMillis;
    private String secondLastDamageCause;

    /** Raw brand string reported by the client on the {@code minecraft:brand}/{@code MC|Brand} channel. */
    private String clientBrand;
    /** True when the reported brand conflicts with the plugin channels the client actually has open. */
    private boolean brandSpoofWarning;
    /** Plugin channels the client registered via the {@code minecraft:register} handshake, last observed. */
    private final Set<String> observedPluginChannels = new java.util.HashSet<>();

    public PlayerProfile(UUID uniqueId) {
        this.uniqueId = uniqueId;
    }

    public boolean isExempt() {
        return System.currentTimeMillis() < this.exemptUntilMillis;
    }

    public void exemptFor(long durationMillis) {
        long now = System.currentTimeMillis();
        this.exemptUntilMillis = Math.max(this.exemptUntilMillis, now + Math.max(0L, durationMillis));
    }

    public void clearExemption() {
        this.exemptUntilMillis = 0L;
    }

    /** Adds to the running airborne descent total; call once per tick while falling. */
    public void accumulateFall(double delta) {
        if (delta > 0.0D) {
            this.fallDistance += delta;
        }
    }

    /** Returns the accumulated fall distance and resets it to zero (call on landing/impact). */
    public double consumeFallDistance() {
        double distance = this.fallDistance;
        this.fallDistance = 0.0D;
        return distance;
    }

    /** Resets the running fall total without returning it (call on any legitimate interruption). */
    public void resetFall() {
        this.fallDistance = 0.0D;
    }

    public boolean isCheckDisabled(String checkId) {
        return checkId != null && this.disabledChecks.contains(checkId.toLowerCase(java.util.Locale.ROOT));
    }

    public void setCheckDisabled(String checkId, boolean disabled) {
        if (checkId == null || checkId.isBlank()) {
            return;
        }
        String normalized = checkId.toLowerCase(java.util.Locale.ROOT);
        if (disabled) {
            this.disabledChecks.add(normalized);
        } else {
            this.disabledChecks.remove(normalized);
        }
    }

    public long recordMovement(long now) {
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        if (this.lastMovementMillis == 0L) {
            this.lastMovementMillis = normalizedNow;
            return 50L;
        }

        long elapsed = Math.max(1L, normalizedNow - this.lastMovementMillis);
        this.lastMovementMillis = normalizedNow;
        this.blinkViolations = Math.max(0.0D, this.blinkViolations - elapsed / 1_000.0D);
        return elapsed;
    }

    public void recordClick(long now) {
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        if (this.lastClickMillis != 0L) {
            long interval = normalizedNow - this.lastClickMillis;
            if (interval >= 15L && interval <= 2_000L) {
                this.clickIntervals.add(interval);
                this.longTermClickIntervals.add(interval);
            }
        }
        this.lastClickMillis = normalizedNow;
    }

    public void recordCombat(long now) {
        this.lastCombatMillis = now > 0L ? now : System.currentTimeMillis();
    }

    /** Records any damage event's timestamp and cause, keeping the two most recent. */
    public void recordDamage(long now, String cause) {
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        this.secondLastDamageMillis = this.lastDamageMillis;
        this.secondLastDamageCause = this.lastDamageCause;
        this.lastDamageMillis = normalizedNow;
        this.lastDamageCause = cause;
    }

    /**
     * True when a damage event with a cause other than {@code excludingCause} landed within
     * {@code windowMillis} of the most recent damage event. Used to bypass the knockback check
     * when a hit is confounded by a second, independent damage/velocity source in the same
     * moment (e.g. fall or fire damage stacking with a melee hit), since the resulting
     * movement can't be cleanly attributed to either source alone.
     */
    public boolean hasConflictingDamage(long now, String excludingCause, long windowMillis) {
        if (this.secondLastDamageCause == null
                || (excludingCause != null && this.secondLastDamageCause.equals(excludingCause))) {
            return false;
        }
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        return normalizedNow - this.secondLastDamageMillis <= Math.max(0L, windowMillis);
    }

    public boolean hasRecentCombat(long now, long windowMillis) {
        if (this.lastCombatMillis == 0L) {
            return false;
        }
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        return normalizedNow - this.lastCombatMillis <= Math.max(0L, windowMillis);
    }

    public void recordServerVelocity(Vector velocity, long now) {
        if (velocity == null) {
            return;
        }

        this.serverHorizontalVelocity = Math.hypot(velocity.getX(), velocity.getZ());
        this.serverVerticalVelocity = velocity.getY();
        this.velocityRecordedMillis = now > 0L ? now : System.currentTimeMillis();
    }

    public double recentHorizontalVelocity(long now, long windowMillis) {
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        if (normalizedNow - this.velocityRecordedMillis > Math.max(0L, windowMillis)) {
            return 0.0D;
        }
        return this.serverHorizontalVelocity;
    }

    public double recentVerticalVelocity(long now, long windowMillis) {
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        if (normalizedNow - this.velocityRecordedMillis > Math.max(0L, windowMillis)) {
            return 0.0D;
        }
        return this.serverVerticalVelocity;
    }

    public void markSuspicious(long now, long windowMillis) {
        this.lastSuspiciousMillis = now > 0L ? now : System.currentTimeMillis();
    }

    public boolean hasRecentSuspicion(long now, long windowMillis) {
        if (this.lastSuspiciousMillis == 0L) {
            return false;
        }
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        return normalizedNow - this.lastSuspiciousMillis <= Math.max(0L, windowMillis);
    }

    public boolean advanceExpensiveSampling(int samplingRate) {
        int rate = Math.max(1, samplingRate);
        this.expensiveSamplingCounter = (this.expensiveSamplingCounter + 1) % rate;
        return this.expensiveSamplingCounter == 0;
    }

    public void accumulateBlinkViolation(double evidence) {
        if (Double.isFinite(evidence) && evidence > 0.0D) {
            this.blinkViolations = Math.min(100.0D, this.blinkViolations + evidence);
        }
    }

    public boolean canRubberband(long now, long cooldownMillis) {
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        return normalizedNow - this.lastRubberbandMillis >= Math.max(0L, cooldownMillis);
    }

    public void markRubberband(long now) {
        this.lastRubberbandMillis = now > 0L ? now : System.currentTimeMillis();
    }

    public double skillScore() {
        if (this.movementRatios.isEmpty()) {
            return 0.0D;
        }
        double consistency = 1.0D - Math.min(1.0D, this.movementRatios.standardDeviation());
        return Math.max(0.0D, consistency * 100.0D);
    }

    public double reactionScore() {
        if (this.clickIntervals.isEmpty()) {
            return 0.0D;
        }
        double average = this.clickIntervals.average();
        double variability = this.clickIntervals.standardDeviation();
        return Math.max(0.0D, Math.min(100.0D, (1_000.0D / Math.max(1.0D, average)) * 10.0D + variability));
    }

    public void setAlertsEnabled(boolean alertsEnabled) {
        this.alertsEnabled = alertsEnabled;
    }

    public void setDebugEnabled(boolean debugEnabled) {
        this.debugEnabled = debugEnabled;
    }

    public void setBypass(boolean bypass) {
        this.bypass = bypass;
    }

    public void setClientBrand(String clientBrand) {
        this.clientBrand = clientBrand;
    }

    public void setBrandSpoofWarning(boolean brandSpoofWarning) {
        this.brandSpoofWarning = brandSpoofWarning;
    }

    /** Replaces the last-known set of plugin channels the client had registered. */
    public void updateObservedPluginChannels(Set<String> channels) {
        this.observedPluginChannels.clear();
        if (channels != null) {
            this.observedPluginChannels.addAll(channels);
        }
    }

    public void resetTransientState() {
        this.exemptUntilMillis = 0L;
        this.lastMovementMillis = 0L;
        this.lastClickMillis = 0L;
        this.lastCombatMillis = 0L;
        this.serverHorizontalVelocity = 0.0D;
        this.serverVerticalVelocity = 0.0D;
        this.velocityRecordedMillis = 0L;
        this.blinkViolations = 0.0D;
        this.expensiveSamplingCounter = 0;
        this.lastDamageMillis = 0L;
        this.lastDamageCause = null;
        this.secondLastDamageMillis = 0L;
        this.secondLastDamageCause = null;
    }
}