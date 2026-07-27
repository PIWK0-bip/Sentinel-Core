package com.skripted.sentinelcore.command;

import com.skripted.sentinelcore.SentinelCorePlugin;
import com.skripted.sentinelcore.calibration.CalibrationCommandHandler;
import com.skripted.sentinelcore.brand.ClientBrandTracker;
import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.profile.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Provides `/ac` administration for dashboards, alerts, profiles, check status, reloads,
 * and the player/group calibration system.
 */
public final class AntiCheatCommand implements CommandExecutor, TabCompleter {
    private final SentinelCorePlugin plugin;
    private final CalibrationCommandHandler calibrationHandler;

    public AntiCheatCommand(SentinelCorePlugin plugin) {
        this.plugin = plugin;
        this.calibrationHandler = new CalibrationCommandHandler(plugin, plugin.getCalibrationManager());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] arguments) {
        if (!sender.hasPermission("sentinelcore.admin")) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("no-permission", "&cYou do not have permission to do that."));
            return true;
        }

        if (arguments.length == 0 || arguments[0].equalsIgnoreCase("gui") || arguments[0].equalsIgnoreCase("inventory")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(this.plugin.getConfigManager().prefix()
                        + this.plugin.getConfigManager().message("players-only", "&cOnly players can use this command."));
                return true;
            }
            Player target = arguments.length > 1 ? Bukkit.getPlayer(arguments[1]) : player;
            if (target == null) {
                sender.sendMessage(this.plugin.getConfigManager().prefix()
                        + this.plugin.getConfigManager().message("player-not-found", "&cThat player is not online."));
                return true;
            }
            this.plugin.getProfileGui().open(player, target);
            return true;
        }

        String subcommand = arguments[0].toLowerCase(Locale.ROOT);
        if (subcommand.equals("alerts") || subcommand.equals("verbose")) {
            return toggleAlerts(sender);
        }
        if (subcommand.equals("debug")) {
            return toggleDebug(sender);
        }
        if (subcommand.equals("reload")) {
            this.plugin.reloadSentinel();
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("reloaded", "&aConfiguration and checks reloaded."));
            return true;
        }
        if (subcommand.equals("profile")) {
            return showProfile(sender, arguments);
        }
        if (subcommand.equals("check")) {
            return showCheck(sender, arguments);
        }
        if (subcommand.equals("bypass")) {
            return toggleBypass(sender, arguments);
        }
        if (subcommand.equals("language")) {
            return selectLanguage(sender, arguments);
        }
        if (subcommand.equals("logs")) {
            this.plugin.getAlertService().recentAlerts().stream().limit(10).forEach(sender::sendMessage);
            return true;
        }
        if (subcommand.equals("calibration") || subcommand.equals("calibrate")) {
            return this.calibrationHandler.handle(sender, arguments.length > 1
                    ? java.util.Arrays.copyOfRange(arguments, 1, arguments.length) : new String[0]);
        }
        if (subcommand.equals("calibration") && arguments.length > 1 && arguments[1].equalsIgnoreCase("reset")) {
            this.plugin.getCalibrationService().reset(sender.getName());
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("calibration-reset", "&aAdaptive calibration reset to config.yml defaults."));
            return true;
        }

        sender.sendMessage(this.plugin.getConfigManager().prefix()
                + this.plugin.getLanguageManager().message(sender, "commands.usage",
                        "&7Usage: &f/ac [profile|alerts|debug|reload|check|logs|bypass|language|calibration|calibrate]"));
        return true;
    }

    private boolean selectLanguage(CommandSender sender, String[] arguments) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("players-only", "&cOnly players can use this command."));
            return true;
        }
        if (arguments.length < 2) {
            player.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getLanguageManager().message(player, "commands.language-usage",
                            "&7Usage: &f/ac language <language>"));
            return true;
        }
        if (!this.plugin.getLanguageManager().setLanguage(player.getUniqueId(), arguments[1])) {
            String available = String.join(", ", this.plugin.getLanguageManager().supportedLanguages().stream().sorted().toList());
            player.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getLanguageManager().message(player, "errors.unsupported-language",
                            "&cUnsupported language. Available: &f{available}", java.util.Map.of("available", available)));
            return true;
        }
        player.sendMessage(this.plugin.getConfigManager().prefix()
                + this.plugin.getLanguageManager().message(player, "language.selected", "&aLanguage set to &f{language}&a.",
                        java.util.Map.of("language", arguments[1])));
        return true;
    }

    private boolean toggleAlerts(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            return true;
        }

        PlayerProfile profile = this.plugin.getProfileManager().getOrCreate(player.getUniqueId());
        profile.setAlertsEnabled(!profile.isAlertsEnabled());
        this.plugin.getAlertService().setAlertRecipient(player.getUniqueId(), profile.isAlertsEnabled());
        String key = profile.isAlertsEnabled() ? "alerts-enabled" : "alerts-disabled";
        String fallback = profile.isAlertsEnabled() ? "&aStaff alerts enabled." : "&eStaff alerts disabled.";
        player.sendMessage(this.plugin.getConfigManager().prefix() + this.plugin.getConfigManager().message(key, fallback));
        return true;
    }

    private boolean toggleDebug(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            return true;
        }

        PlayerProfile profile = this.plugin.getProfileManager().getOrCreate(player.getUniqueId());
        profile.setDebugEnabled(!profile.isDebugEnabled());
        String key = profile.isDebugEnabled() ? "debug-enabled" : "debug-disabled";
        String fallback = profile.isDebugEnabled() ? "&aDebug mode enabled." : "&eDebug mode disabled.";
        player.sendMessage(this.plugin.getConfigManager().prefix() + this.plugin.getConfigManager().message(key, fallback));
        return true;
    }

    private boolean showProfile(CommandSender sender, String[] arguments) {
        Player target = arguments.length > 1 ? Bukkit.getPlayer(arguments[1])
                : sender instanceof Player player ? player : null;
        if (target == null) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("player-not-found", "&cThat player is not online."));
            return true;
        }

        PlayerProfile profile = this.plugin.getProfileManager().getOrCreate(target.getUniqueId());
        sender.sendMessage(this.plugin.getConfigManager().prefix() + "§b" + target.getName() + " §7profile:");
        sender.sendMessage("§7Skill: §f" + String.format("%.2f", profile.skillScore())
                + " §7Reaction: §f" + String.format("%.2f", profile.reactionScore())
                + " §7Violations: §f" + String.format("%.2f", this.plugin.getCheckRegistry().totalViolations(target)));
        sender.sendMessage("§7Client brand: " + ClientBrandTracker.formatForAdmin(profile));
        return true;
    }

    private boolean showCheck(CommandSender sender, String[] arguments) {
        if (arguments.length < 2) {
            String names = this.plugin.getCheckRegistry().checks().stream()
                    .map(AbstractEvidenceCheck::id).reduce((left, right) -> left + ", " + right).orElse("none");
            sender.sendMessage(this.plugin.getConfigManager().prefix() + "§7Checks: §f" + names);
            return true;
        }

        AbstractEvidenceCheck check = this.plugin.getCheckRegistry().find(arguments[1]);
        if (check == null) {
            sender.sendMessage(this.plugin.getConfigManager().prefix() + "§cUnknown check.");
            return true;
        }

        sender.sendMessage(this.plugin.getConfigManager().prefix() + "§b" + check.id() + " §7is registered.");
        return true;
    }

    private boolean toggleBypass(CommandSender sender, String[] arguments) {
        if (arguments.length < 2) {
            sender.sendMessage(this.plugin.getConfigManager().prefix() + "§7Usage: §f/ac bypass <player>");
            return true;
        }

        Player target = Bukkit.getPlayer(arguments[1]);
        if (target == null) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("player-not-found", "&cThat player is not online."));
            return true;
        }

        PlayerProfile profile = this.plugin.getProfileManager().getOrCreate(target.getUniqueId());
        profile.setBypass(!profile.isBypass());
        String key = profile.isBypass() ? "bypass-enabled" : "bypass-disabled";
        String fallback = profile.isBypass() ? "&eBypass enabled for &f{player}&e." : "&aBypass disabled for &f{player}&a.";
        sender.sendMessage(this.plugin.getConfigManager().prefix()
                + this.plugin.getConfigManager().message(key, fallback).replace("{player}", target.getName()));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] arguments) {
        if (arguments.length == 1) {
            return prefixMatches(arguments[0], List.of("gui", "inventory", "profile", "alerts", "verbose", "debug",
                    "reload", "check", "logs", "bypass", "language", "calibration", "calibrate"));
        }
        if (arguments.length == 2 && List.of("gui", "inventory", "profile", "bypass").contains(arguments[0].toLowerCase(Locale.ROOT))) {
            return prefixMatches(arguments[1], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
        }
        if (arguments.length == 2 && (arguments[0].equalsIgnoreCase("calibration") || arguments[0].equalsIgnoreCase("calibrate"))) {
            return prefixMatches(arguments[1], List.of("player", "group", "status", "cancel"));
        }
        if (arguments.length == 3 && (arguments[0].equalsIgnoreCase("calibration") || arguments[0].equalsIgnoreCase("calibrate"))
                && (arguments[1].equalsIgnoreCase("player") || arguments[1].equalsIgnoreCase("cancel"))) {
            return prefixMatches(arguments[2], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
        }
        if (arguments.length == 3 && (arguments[0].equalsIgnoreCase("calibration") || arguments[0].equalsIgnoreCase("calibrate"))
                && arguments[1].equalsIgnoreCase("cancel")) {
            return prefixMatches(arguments[2], List.of("all"));
        }
        if (arguments.length == 2 && arguments[0].equalsIgnoreCase("check")) {
            return prefixMatches(arguments[1], this.plugin.getCheckRegistry().checks().stream().map(AbstractEvidenceCheck::id).toList());
        }
        if (arguments.length == 2 && arguments[0].equalsIgnoreCase("language")) {
            return prefixMatches(arguments[1], this.plugin.getLanguageManager().supportedLanguages().stream().sorted().toList());
        }
        return List.of();
    }

    private List<String> prefixMatches(String input, List<String> options) {
        List<String> matches = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(input.toLowerCase(Locale.ROOT))) {
                matches.add(option);
            }
        }
        return matches;
    }
}