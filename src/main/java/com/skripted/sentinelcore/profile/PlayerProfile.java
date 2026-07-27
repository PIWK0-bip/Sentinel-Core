package com.skripted.sentinelcore.profile;

import com.skripted.sentinelcore.packet.RawMovementState;
import lombok.Getter;
import org.bukkit.Location;
import org.bukkit.util.Vector;

import java.util.Set;
import java.util.UUID;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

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
    // Written on the Netty decode thread (PacketMovementListener), drained on the main
    // thread once per tick by the movement prediction engine. ConcurrentLinkedQueue is
    // lock-free for this single-producer/single-consumer-per-player pattern and needs no
    // external synchronization here.
    private final Queue<RawMovementState> pendingRawMovement = new ConcurrentLinkedQueue<>();
    private static final int MAX_PENDING_RAW_MOVEMENT = 40;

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

    /**
     * Vertical-check "grace" deadline (millis epoch). While {@code now < graceUntilMillis},
     * the Flight/GroundSpoof checks suspend strict vY/ground-truth scoring. Extended, not
     * overwritten, so overlapping grants (e.g. knockback immediately after a slime bounce)
     * don't shorten an existing window.
     */
    private long verticalGraceUntilMillis;

    /** Previous tick's observed vertical delta (vY), used for the physics-curve simulation. */
    private double lastVerticalDelta;

    /** Last location observed while the player was legitimately, physically grounded. */
    private Location safeGroundLocation;

    /** Timestamp of the last tick the player was confirmed grounded on ice (any variant). */
    private long lastIceContactMillis;
    private long lastSprintJumpMillis;

    /** Most recently observed {@code Player#getPing()} sample, used to detect latency spikes. */
    private int lastObservedPingMillis = -1;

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

    /**
     * Extends the vertical-check grace window. Used after events that legitimately
     * disrupt normal vY physics: explosion/knockback, slime block or bed bounce,
     * Riptide/Wind Charge impulses, and vehicle exit/teleport.
     */
    public void grantVerticalGrace(long durationMillis) {
        long now = System.currentTimeMillis();
        this.verticalGraceUntilMillis = Math.max(this.verticalGraceUntilMillis, now + Math.max(0L, durationMillis));
    }

    public boolean hasVerticalGrace(long now) {
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        return normalizedNow < this.verticalGraceUntilMillis;
    }

    public void recordVerticalDelta(double delta) {
        this.lastVerticalDelta = delta;
    }

    /** Records the player's location while they are confirmed to be physically grounded. */
    public void recordSafeGroundLocation(Location location) {
        this.safeGroundLocation = location == null ? null : location.clone();
    }

    /** Returns a defensive copy of the last known safe ground location, or {@code null} if none recorded yet. */
    public Location safeGroundLocation() {
        return this.safeGroundLocation == null ? null : this.safeGroundLocation.clone();
    }

    /** Records that the player was just observed grounded on ice - call once per tick while grounded on ice. */
    public void markIceContact(long now) {
        this.lastIceContactMillis = now > 0L ? now : System.currentTimeMillis();
    }

    /**
     * True when the player was grounded on ice within {@code windowMillis} of {@code now}.
     * Used to keep granting bunny-hop momentum tolerance for a short window after a player
     * leaves the ice block underfoot (e.g. mid-jump), since the accumulated horizontal
     * velocity doesn't vanish the instant they leave the ground.
     */
    public boolean hasRecentIceContact(long now, long windowMillis) {
        if (this.lastIceContactMillis == 0L) {
            return false;
        }
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        return normalizedNow - this.lastIceContactMillis <= Math.max(0L, windowMillis);
    }

    /**
     * Records that the player just left the ground while sprinting - the instant vanilla
     * applies its one-time forward "lunge" (an extra burst of horizontal velocity baked
     * into the jump takeoff itself, separate from and in addition to any Jump Boost
     * potion effect). Call once, on the wasOnGround -> airborne transition.
     */
    public void markSprintJump(long now) {
        this.lastSprintJumpMillis = now > 0L ? now : System.currentTimeMillis();
    }

    /**
     * True when the player left the ground on a sprinting jump within {@code windowMillis}
     * of {@code now}. Used to grant a short one-time tolerance boost covering the vanilla
     * lunge, which MovementSimulator's steady-state speed model otherwise doesn't account
     * for and which would otherwise false-flag the takeoff tick as overspeed.
     */
    public boolean hasRecentSprintJump(long now, long windowMillis) {
        if (this.lastSprintJumpMillis == 0L) {
            return false;
        }
        long normalizedNow = now > 0L ? now : System.currentTimeMillis();
        return normalizedNow - this.lastSprintJumpMillis <= Math.max(0L, windowMillis);
    }

    /**
     * Compares the newly observed ping against the last sample and reports whether it
     * jumped by more than {@code spikeDeltaMillis} in a single tick - a strong signal of
     * a connection stall/timeout event rather than ordinary jitter, since ordinary ping
     * fluctuation is gradual. Always records the new sample regardless of outcome.
     */
    public boolean recordPingAndCheckSpike(int currentPingMillis, int spikeDeltaMillis) {
        int previous = this.lastObservedPingMillis;
        this.lastObservedPingMillis = currentPingMillis;
        if (previous < 0) {
            return false;
        }
        return (currentPingMillis - previous) >= Math.max(1, spikeDeltaMillis);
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
        this.verticalGraceUntilMillis = 0L;
        this.lastVerticalDelta = 0.0D;
        this.safeGroundLocation = null;
        this.lastIceContactMillis = 0L;
        this.lastSprintJumpMillis = 0L;
        this.lastObservedPingMillis = -1;
    }

    /**
     * Called from the Netty decode thread only ({@code PacketMovementListener}).
     * Bounds the queue defensively: if a check stops draining (bug, disabled
     * check, exception loop) this caps memory instead of growing unbounded
     * for the life of the session, at the cost of silently dropping the
     * oldest unread samples once the cap is hit.
     */
    public void enqueueRawMovement(RawMovementState state) {
        this.pendingRawMovement.add(state);
        while (this.pendingRawMovement.size() > MAX_PENDING_RAW_MOVEMENT) {
            this.pendingRawMovement.poll();
        }
    }

    /**
     * Called from the main thread only. Removes and returns the oldest
     * unread raw packet, or {@code null} if none are pending. The prediction
     * engine should drain this fully, in order, once per tick - packets can
     * legitimately arrive in bursts (e.g. after a lag spike), and skipping
     * straight to the newest one would silently discard the exact
     * intermediate positions a flight/speed check needs to validate.
     */
    public RawMovementState pollRawMovement() {
        return this.pendingRawMovement.poll();
    }

    public boolean hasPendingRawMovement() {
        return !this.pendingRawMovement.isEmpty();
    }
}