package com.skripted.sentinelcore.calibration;

import com.skripted.sentinelcore.SentinelCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Handles the {@code /ac calibrate} subcommand logic, including parsing
 * player names and group comma-separated lists, then delegating to
 * {@link ActiveCalibrationManager}.
 *
 * <p>Usage:</p>
 * <pre>
 * /ac calibrate player <nick>
 * /ac calibrate group <nick1,nick2,nick3,...>
 * /ac calibrate status
 * /ac calibrate cancel [player]
 * /ac calibrate cancel all
 * </pre>
 */
public final class CalibrationCommandHandler {

    private final SentinelCorePlugin plugin;
    private final ActiveCalibrationManager manager;

    public CalibrationCommandHandler(SentinelCorePlugin plugin, ActiveCalibrationManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    /**
     * Routes the calibrate subcommand arguments to the appropriate action.
     *
     * @param sender    command sender
     * @param arguments remaining arguments after "calibrate"
     * @return true if handled
     */
    public boolean handle(CommandSender sender, String[] arguments) {
        if (arguments.length < 1) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + "§7Usage: §f/ac calibrate §bplayer §3<name> §7| §f/ac calibrate §bgroup §3<name1,name2,...> §7| "
                    + "§f/ac calibrate §bstatus §7| §f/ac calibrate §bcancel §7[player|all]");
            return true;
        }

        String action = arguments[0].toLowerCase(Locale.ROOT);

        // /ac calibrate status
        if (action.equals("status")) {
            return showStatus(sender);
        }

        // /ac calibrate cancel [player|all]
        if (action.equals("cancel")) {
            return cancelCalibration(sender, arguments.length > 1 ? arguments[1] : null);
        }

        // /ac calibrate player <name>
        if (action.equals("player")) {
            if (arguments.length < 2) {
                sender.sendMessage(this.plugin.getConfigManager().prefix()
                        + "§7Usage: §f/ac calibrate §bplayer §3<name>");
                return true;
            }
            return startPlayerCalibration(sender, arguments[1]);
        }

        // /ac calibrate group <name1,name2,name3,...>
        if (action.equals("group")) {
            if (arguments.length < 2) {
                sender.sendMessage(this.plugin.getConfigManager().prefix()
                        + "§7Usage: §f/ac calibrate §bgroup §3<name1,name2,...>");
                return true;
            }
            return startGroupCalibration(sender, arguments[1]);
        }

        sender.sendMessage(this.plugin.getConfigManager().prefix()
                + "§7Usage: §f/ac calibrate §bplayer §3<name> §7| §f/ac calibrate §bgroup §3<name1,name2,...>");
        return true;
    }

    private boolean startPlayerCalibration(CommandSender sender, String name) {
        Player target = Bukkit.getPlayer(name);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("player-not-found", "&cThat player is not online."));
            return true;
        }

        List<UUID> ids = List.of(target.getUniqueId());
        List<String> started = this.manager.startCalibration(sender.getName(), ids);

        if (started.isEmpty()) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + "§cCould not start calibration for §f" + name + "§c. They may already be calibrating.");
        } else {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + "§aCalibration started for §f" + target.getName() + "§a. "
                    + "They are now bypassing checks during calibration.");
        }
        return true;
    }

    private boolean startGroupCalibration(CommandSender sender, String groupList) {
        String[] names = groupList.split(",");
        List<UUID> ids = new ArrayList<>();
        List<String> notFound = new ArrayList<>();

        for (String raw : names) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Player target = Bukkit.getPlayer(trimmed);
            if (target == null || !target.isOnline()) {
                notFound.add(trimmed);
            } else {
                ids.add(target.getUniqueId());
            }
        }

        if (ids.isEmpty()) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + "§cNone of the specified players are online.");
            return true;
        }

        List<String> started = this.manager.startCalibration(sender.getName(), ids);

        StringBuilder msg = new StringBuilder(this.plugin.getConfigManager().prefix())
                .append("§aCalibration started for §f").append(String.join("§7, §f", started)).append("§a.");

        if (!notFound.isEmpty()) {
            msg.append(" §eNot found/offline: §f").append(String.join("§7, §f", notFound)).append("§e.");
        }

        sender.sendMessage(msg.toString());
        return true;
    }

    private boolean showStatus(CommandSender sender) {
        var sessions = this.manager.activeSessionIds();
        if (sessions.isEmpty()) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + "§eNo active calibration sessions.");
            return true;
        }

        sender.sendMessage(this.plugin.getConfigManager().prefix()
                + "§bActive calibrations §7(" + sessions.size() + "):");
        for (UUID id : sessions) {
            CalibrationSession session = this.manager.session(id);
            Player player = Bukkit.getPlayer(id);
            String name = player != null ? player.getName() : id.toString().substring(0, 8);
            if (session != null) {
                sender.sendMessage("§7- §f" + name + " §7(" + session.totalSamples() + " samples)");
            } else {
                sender.sendMessage("§7- §f" + name + " §7(finishing...)");
            }
        }
        return true;
    }

    private boolean cancelCalibration(CommandSender sender, String target) {
        if (target == null || target.equalsIgnoreCase("all")) {
            this.manager.cancelAll("requested by " + sender.getName());
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + "§eAll active calibrations cancelled.");
            return true;
        }

        Player player = Bukkit.getPlayer(target);
        if (player == null || !player.isOnline()) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + this.plugin.getConfigManager().message("player-not-found", "&cThat player is not online."));
            return true;
        }

        if (!this.manager.isCalibrating(player.getUniqueId())) {
            sender.sendMessage(this.plugin.getConfigManager().prefix()
                    + "§cThat player is not currently being calibrated.");
            return true;
        }

        this.manager.cancelCalibration(player.getUniqueId(), "cancelled by " + sender.getName());
        sender.sendMessage(this.plugin.getConfigManager().prefix()
                + "§eCalibration cancelled for §f" + player.getName() + "§e.");
        return true;
    }
}