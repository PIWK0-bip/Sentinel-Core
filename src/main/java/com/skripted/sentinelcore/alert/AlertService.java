package com.skripted.sentinelcore.alert;

import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.profile.ProfileManager;
import lombok.Getter;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Delivers staff alerts and retains a bounded recent evidence feed for administrators.
 */
@Getter
public final class AlertService {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final ProfileManager profileManager;
    private final Deque<String> recentAlerts = new ArrayDeque<>();
    private final Set<UUID> alertRecipients = new HashSet<>();

    public AlertService(JavaPlugin plugin, ConfigManager configManager, ProfileManager profileManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.profileManager = profileManager;
    }

    /**
     * Broadcasts one formatted detection alert to opted-in permitted staff and the console.
     *
     * @param player flagged player
     * @param checkId check identifier
     * @param violations accumulated violations
     * @param confidence confidence score
     * @param detail concise diagnostic detail
     */
    public void alert(Player player, String checkId, double violations, double confidence, String detail) {
        this.alert(player, checkId, violations, confidence, detail, 0);
    }

    public void alert(Player player, String checkId, double violations, double confidence, String detail, int suppressedReports) {
        String aggregation = suppressedReports > 0 ? " §7(+" + suppressedReports + " grouped)" : "";
        String message = this.configManager.prefix() + "§c" + player.getName() + " §7failed §b" + checkId
                + " §7VL: §f" + String.format("%.2f", violations)
                + " §7Confidence: §f" + String.format("%.0f%%", confidence * 100.0D)
                + aggregation + " §8(" + detail + "§8)";

        this.plugin.getLogger().info(message.replace('§', '&'));
        for (UUID recipientId : this.alertRecipients) {
            Player staff = Bukkit.getPlayer(recipientId);
            if (staff != null && staff.hasPermission(this.configManager.alertPermission())) {
                staff.sendMessage(message);
            }
        }

        this.recentAlerts.addFirst(message);
        while (this.recentAlerts.size() > 40) {
            this.recentAlerts.removeLast();
        }
    }

    public void setAlertRecipient(UUID playerId, boolean enabled) {
        if (enabled) {
            this.alertRecipients.add(playerId);
        } else {
            this.alertRecipients.remove(playerId);
        }
    }

    public void removeAlertRecipient(UUID playerId) {
        this.alertRecipients.remove(playerId);
    }

    public List<String> recentAlerts() {
        return List.copyOf(this.recentAlerts);
    }
}