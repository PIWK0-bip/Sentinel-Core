package com.skripted.sentinelcore.listener;

import com.skripted.sentinelcore.alert.AlertService;
import com.skripted.sentinelcore.calibration.ActiveCalibrationManager;
import com.skripted.sentinelcore.check.CheckRegistry;
import com.skripted.sentinelcore.language.LanguageManager;
import com.skripted.sentinelcore.profile.ProfileManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Releases per-session state promptly when a player disconnects.
 */
public final class SessionListener implements Listener {
    private final CheckRegistry checkRegistry;
    private final ProfileManager profileManager;
    private final AlertService alertService;
    private final LanguageManager languageManager;
    private final ActiveCalibrationManager calibrationManager;

    public SessionListener(CheckRegistry checkRegistry, ProfileManager profileManager, AlertService alertService,
                           LanguageManager languageManager, ActiveCalibrationManager calibrationManager) {
        this.checkRegistry = checkRegistry;
        this.profileManager = profileManager;
        this.alertService = alertService;
        this.languageManager = languageManager;
        this.calibrationManager = calibrationManager;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        var playerId = event.getPlayer().getUniqueId();
        this.checkRegistry.removePlayer(playerId);
        this.profileManager.remove(playerId);
        this.alertService.removeAlertRecipient(playerId);
        this.languageManager.removePlayer(playerId);
        this.calibrationManager.removePlayer(playerId);
    }
}