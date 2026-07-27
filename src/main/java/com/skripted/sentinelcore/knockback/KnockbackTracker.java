package com.skripted.sentinelcore.knockback;

import com.skripted.sentinelcore.check.impl.KnockbackSample;
import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.profile.PlayerProfile;
import com.skripted.sentinelcore.profile.ProfileManager;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-player state machine correlating server-applied knockback velocity with
 * the client's realized movement over the next 1-3 ticks (the "Physics
 * Window"), gated by a {@link KnockbackSyncService} round-trip so packets
 * already in flight before the knockback was sent are never mistaken for the
 * client's response to it.
 *
 * <p>Lifecycle for a single hit: {@link #registerExpectedVelocity} (on the
 * {@code PlayerVelocityEvent}) &rarr; {@link #openWindow} (on the sync echo,
 * or immediately as a fallback) &rarr; repeated {@link #feedMovement} calls
 * from {@code PlayerMoveEvent} until the configured tick count is reached,
 * at which point a finished {@link KnockbackSample} is returned for
 * dispatch to {@link com.skripted.sentinelcore.check.impl.KnockbackCheck}.</p>
 */
public final class KnockbackTracker {
    /** Damage cause used to correlate knockback registration; must match DetectionListener's attack handler. */
    public static final String COMBAT_DAMAGE_CAUSE = "ENTITY_ATTACK";

    private final ConfigManager configManager;
    private final ProfileManager profileManager;
    private final Map<UUID, PendingKnockback> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> registeredPing = new ConcurrentHashMap<>();

    public KnockbackTracker(ConfigManager configManager, ProfileManager profileManager) {
        this.configManager = configManager;
        this.profileManager = profileManager;
    }

    /**
     * Registers the server-applied velocity as a knockback candidate. The caller is
     * responsible for having already confirmed this velocity event is combat-correlated
     * (not an explosion, ender pearl, elytra boost, or other plugin-driven push) -
     * see {@link #COMBAT_DAMAGE_CAUSE} and {@code ConfigManager#knockbackCombatCorrelationWindowMillis}.
     */
    public void registerExpectedVelocity(Player player, Vector expected, long now) {
        if (expected == null) {
            return;
        }
        PendingKnockback candidate = new PendingKnockback(expected, now);
        if (candidate.expectedHorizontal < this.configManager.knockbackMinExpectedHorizontal()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        this.registeredPing.put(playerId, Math.max(0, player.getPing()));
        this.pending.put(playerId, candidate);
    }

    /** Opens the physics window once the sync round-trip confirms the client has processed the velocity packet. */
    public void openWindow(UUID playerId, long now) {
        PendingKnockback candidate = this.pending.get(playerId);
        if (candidate != null && !candidate.windowOpen) {
            candidate.windowOpen = true;
            candidate.windowOpenAtMillis = now;
        }
    }

    /**
     * Feeds one tick of realized movement into any open knockback window for this player.
     * Returns the finished sample once the window closes, or {@code null} while it's still
     * accumulating, still waiting on the sync echo, or there's nothing pending.
     */
    public KnockbackSample feedMovement(Player player, double deltaX, double deltaY, double deltaZ,
                                         boolean collidedHorizontally, boolean inLiquid, boolean climbing, long now) {
        UUID playerId = player.getUniqueId();
        PendingKnockback candidate = this.pending.get(playerId);
        if (candidate == null) {
            return null;
        }

        if (!candidate.windowOpen) {
            if (now - candidate.registeredAtMillis > this.configManager.knockbackSyncTimeoutMillis()) {
                // Sync round-trip never came back (packetevents absent and no fallback was wired,
                // or the echo was lost) - discard rather than risk measuring against packets that
                // were already in flight before the knockback was even sent.
                this.pending.remove(playerId);
                this.registeredPing.remove(playerId);
            }
            return null;
        }

        // Project realized displacement onto the knockback's own horizontal direction so
        // strafing/turning during the window isn't misread as "the knockback was resisted".
        double horizontalAlongKb = deltaX * candidate.directionX + deltaZ * candidate.directionZ;
        candidate.accumulatedHorizontal += horizontalAlongKb;
        candidate.accumulatedVertical += deltaY;
        candidate.touchedWallInKbDirection |= collidedHorizontally;
        candidate.inLiquid |= inLiquid;
        candidate.climbing |= climbing;
        candidate.inVehicle |= player.isInsideVehicle();
        candidate.ticksObserved++;

        if (candidate.ticksObserved < this.configManager.knockbackSyncWindowTicks()) {
            return null;
        }

        this.pending.remove(playerId);
        return finish(player, candidate, now);
    }

    private KnockbackSample finish(Player player, PendingKnockback candidate, long now) {
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());
        UUID playerId = player.getUniqueId();

        int currentPing = Math.max(0, player.getPing());
        Integer previousPing = this.registeredPing.remove(playerId);
        boolean highPing = currentPing > this.configManager.knockbackMaxSafePingMillis();
        boolean highJitter = previousPing != null
                && Math.abs(currentPing - previousPing) > this.configManager.knockbackMaxPingJitterMillis();

        boolean conflictingDamage = profile.hasConflictingDamage(now, COMBAT_DAMAGE_CAUSE,
                this.configManager.knockbackCombatCorrelationWindowMillis());

        return new KnockbackSample(
                playerId,
                now,
                candidate.expectedHorizontal,
                candidate.expectedVertical,
                Math.max(0.0D, candidate.accumulatedHorizontal),
                candidate.accumulatedVertical,
                candidate.ticksObserved,
                candidate.directionX,
                candidate.directionZ,
                candidate.touchedWallInKbDirection,
                candidate.inLiquid,
                candidate.climbing,
                candidate.inVehicle,
                conflictingDamage,
                highPing,
                highJitter
        );
    }

    /** Drops any pending knockback for this player without scoring it - used on quit/teleport/respawn. */
    public void removePlayer(UUID playerId) {
        this.pending.remove(playerId);
        this.registeredPing.remove(playerId);
    }
}
