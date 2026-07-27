package com.skripted.sentinelcore.listener;

import com.skripted.sentinelcore.alert.AlertService;
import com.skripted.sentinelcore.calibration.ActiveCalibrationManager;
import com.skripted.sentinelcore.check.CheckRegistry;
import com.skripted.sentinelcore.knockback.KnockbackTracker;
import com.skripted.sentinelcore.language.LanguageManager;
import com.skripted.sentinelcore.profile.ProfileManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;

/**
 * Releases per-session state promptly when a player disconnects, and grants a brief
 * movement-prediction exemption around teleports and respawns.
 *
 * <p>A teleport (warp command, plugin-driven repositioning, portal, /spawn) or a
 * respawn produces a single-tick position delta with no relationship to normal
 * physics — left unexempted, the very next {@code PlayerMoveEvent} the movement and
 * vertical-motion checks see is measured against the pre-teleport location and gets
 * misread as an impossible jump in speed or altitude. This was a leading cause of
 * checks flagging legitimate actions as prediction errors.</p>
 *
 * <p>The same teleport/respawn discontinuity would corrupt an in-flight knockback
 * measurement (the accumulated displacement would include the teleport itself), so
 * any pending {@link KnockbackTracker} state for the player is dropped rather than
 * scored.</p>
 */
public final class SessionListener implements Listener {
    private final CheckRegistry checkRegistry;
    private final ProfileManager profileManager;
    private final AlertService alertService;
    private final LanguageManager languageManager;
    private final ActiveCalibrationManager calibrationManager;
    private final com.skripted.sentinelcore.config.ConfigManager configManager;
    private final KnockbackTracker knockbackTracker;

    public SessionListener(CheckRegistry checkRegistry, ProfileManager profileManager, AlertService alertService,
                           LanguageManager languageManager, ActiveCalibrationManager calibrationManager,
                           com.skripted.sentinelcore.config.ConfigManager configManager) {
        this(checkRegistry, profileManager, alertService, languageManager, calibrationManager, configManager, null);
    }

    public SessionListener(CheckRegistry checkRegistry, ProfileManager profileManager, AlertService alertService,
                           LanguageManager languageManager, ActiveCalibrationManager calibrationManager,
                           com.skripted.sentinelcore.config.ConfigManager configManager,
                           KnockbackTracker knockbackTracker) {
        this.checkRegistry = checkRegistry;
        this.profileManager = profileManager;
        this.alertService = alertService;
        this.languageManager = languageManager;
        this.calibrationManager = calibrationManager;
        this.configManager = configManager;
        this.knockbackTracker = knockbackTracker;
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        this.profileManager.getOrCreate(event.getPlayer().getUniqueId())
                .exemptFor(this.configManager.movementEnvironmentExemptionMillis());
        if (this.knockbackTracker != null) {
            this.knockbackTracker.removePlayer(event.getPlayer().getUniqueId());
        }
    }

    /**
     * Rule 3 ("10 ticks of leniency"): dismounting a boat/horse/minecart hands the player
     * a residual velocity from the vehicle that doesn't follow normal jump/fall physics -
     * exempt movement outright and additionally suspend strict Flight/GroundSpoof vY
     * scoring for the configured grace window.
     */
    @EventHandler(ignoreCancelled = true)
    public void onVehicleExit(VehicleExitEvent event) {
        if (!(event.getExited() instanceof Player player)) {
            return;
        }
        var profile = this.profileManager.getOrCreate(player.getUniqueId());
        profile.exemptFor(this.configManager.movementEnvironmentExemptionMillis());
        profile.grantVerticalGrace(this.configManager.verticalGraceVehicleExitMillis());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        this.profileManager.getOrCreate(event.getPlayer().getUniqueId())
                .exemptFor(this.configManager.movementEnvironmentExemptionMillis());
        if (this.knockbackTracker != null) {
            this.knockbackTracker.removePlayer(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        var playerId = event.getPlayer().getUniqueId();
        this.checkRegistry.removePlayer(playerId);
        this.profileManager.remove(playerId);
        this.alertService.removeAlertRecipient(playerId);
        this.languageManager.removePlayer(playerId);
        this.calibrationManager.removePlayer(playerId);
        if (this.knockbackTracker != null) {
            this.knockbackTracker.removePlayer(playerId);
        }
    }
}