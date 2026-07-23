package com.skripted.sentinelcore.punishment;

import com.skripted.sentinelcore.alert.AlertService;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.config.ConfigManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Centralizes evidence-qualified staff notification and optional terminal
 * enforcement. Kick and ban commands remain disabled until an administrator
 * configures a positive threshold.
 */
public final class PunishmentService {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final AlertService alertService;
    private final Set<UUID> terminallyEnforced = ConcurrentHashMap.newKeySet();

    public PunishmentService(JavaPlugin plugin, ConfigManager configManager, AlertService alertService) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.alertService = alertService;
    }

    public void handle(Player player, CheckOutcome outcome, double violations, double confidence, int suppressedReports) {
        this.alertService.alert(player, outcome.checkId(), violations, confidence, outcome.detail(), suppressedReports);
        enforceTerminalAction(player, violations, confidence);
    }

    public void handle(Player player, CheckOutcome outcome, double violations, double confidence) {
        handle(player, outcome, violations, confidence, 0);
    }

    public void removePlayer(UUID playerId) {
        this.terminallyEnforced.remove(playerId);
    }

    private void enforceTerminalAction(Player player, double violations, double confidence) {
        if (player == null || !player.isOnline() || confidence < this.configManager.actionConfidence()
                || !this.terminallyEnforced.add(player.getUniqueId())) {
            return;
        }

        double banThreshold = this.configManager.enforcementBanViolations();
        if (banThreshold > 0.0D && violations >= banThreshold) {
            dispatch(player, this.configManager.enforcementBanCommand());
            return;
        }

        double kickThreshold = this.configManager.enforcementKickViolations();
        if (kickThreshold > 0.0D && violations >= kickThreshold) {
            dispatch(player, this.configManager.enforcementKickCommand());
            return;
        }

        this.terminallyEnforced.remove(player.getUniqueId());
    }

    private void dispatch(Player player, String template) {
        String command = template == null ? "" : template.replace("{player}", player.getName()).trim();
        if (command.isEmpty()) {
            this.terminallyEnforced.remove(player.getUniqueId());
            return;
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        this.plugin.getLogger().warning("Executed SentinelCore terminal enforcement for " + player.getName() + ".");
    }
}
