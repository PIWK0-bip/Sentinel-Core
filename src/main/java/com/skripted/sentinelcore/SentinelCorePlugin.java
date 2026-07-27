package com.skripted.sentinelcore;

import com.skripted.sentinelcore.alert.AlertService;
import com.skripted.sentinelcore.calibration.ActiveCalibrationManager;
import com.skripted.sentinelcore.calibration.CalibrationAuditLog;
import com.skripted.sentinelcore.calibration.GlobalCalibrationService;
import com.skripted.sentinelcore.brand.ClientBrandTracker;
import com.skripted.sentinelcore.check.CheckProfiler;
import com.skripted.sentinelcore.check.CheckRegistry;
import com.skripted.sentinelcore.check.PerformanceProfile;
import com.skripted.sentinelcore.check.impl.BadPacketCheck;
import com.skripted.sentinelcore.check.impl.ClickPatternCheck;
import com.skripted.sentinelcore.check.impl.FallCheck;
import com.skripted.sentinelcore.check.impl.FlightCheck;
import com.skripted.sentinelcore.check.impl.GroundSpoofCheck;
import com.skripted.sentinelcore.check.impl.JesusCheck;
import com.skripted.sentinelcore.check.impl.KnockbackCheck;
import com.skripted.sentinelcore.check.impl.MovementEnvelopeCheck;
import com.skripted.sentinelcore.check.impl.ReachValidationCheck;
import com.skripted.sentinelcore.check.impl.RotationAimCheck;
import com.skripted.sentinelcore.check.impl.SpiderCheck;
import com.skripted.sentinelcore.check.impl.StepCheck;
import com.skripted.sentinelcore.check.impl.TimerCheck;
import com.skripted.sentinelcore.check.impl.VerticalMotionCheck;
import com.skripted.sentinelcore.command.AntiCheatCommand;
import com.skripted.sentinelcore.compat.VersionCompatibility;
import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.gui.ProfileGui;
import com.skripted.sentinelcore.gui.ProfileGuiListener;
import com.skripted.sentinelcore.knockback.KnockbackSyncService;
import com.skripted.sentinelcore.knockback.KnockbackTracker;
import com.skripted.sentinelcore.language.LanguageManager;
import com.skripted.sentinelcore.listener.DetectionListener;
import com.skripted.sentinelcore.listener.SessionListener;
import com.skripted.sentinelcore.packet.PacketMovementListener;
import com.skripted.sentinelcore.profile.ProfileManager;
import com.skripted.sentinelcore.punishment.PunishmentService;
import lombok.Getter;
import com.github.retrooper.packetevents.PacketEvents;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.stream.Collectors;

/**
 * Production lifecycle and dependency composition root for SentinelCore.
 */
@Getter
public final class SentinelCorePlugin extends JavaPlugin {
    private ConfigManager configManager;
    private ProfileManager profileManager;
    private LanguageManager languageManager;
    private AlertService alertService;
    private PunishmentService punishmentService;
    private GlobalCalibrationService calibrationService;
    private ActiveCalibrationManager calibrationManager;
    private PerformanceProfile performanceProfile;
    private CheckRegistry checkRegistry;
    private ProfileGui profileGui;
    private CalibrationAuditLog auditLog;
    private KnockbackTracker knockbackTracker;
    private KnockbackSyncService knockbackSyncService;
    private PacketMovementListener packetMovementListener;
    private ClientBrandTracker clientBrandTracker;
    private com.skripted.sentinelcore.logging.ViolationFileLogger violationFileLogger;
    private BukkitTask maintenanceTask;
    private BukkitTask calibrationTask;

    @Override
    public void onEnable() {
        if (Runtime.version().feature() < 21) {
            getLogger().severe("SentinelCore requires Java 21 or newer.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        if (!VersionCompatibility.isSupported()) {
            getLogger().warning(VersionCompatibility.unsupportedMessage());
        } else {
            getLogger().info(VersionCompatibility.supportedMessage());
        }

        saveDefaultConfig();
        this.configManager = new ConfigManager(this);
        this.configManager.reload();

        this.profileManager = new ProfileManager();
        this.languageManager = new LanguageManager(this, this.configManager);
        this.languageManager.load();
        this.alertService = new AlertService(this, this.configManager, this.profileManager);
        this.punishmentService = new PunishmentService(this, this.configManager, this.alertService);
        this.auditLog = new CalibrationAuditLog(this);
        this.calibrationService = new GlobalCalibrationService(this, this.configManager, this.auditLog);
        this.calibrationManager = new ActiveCalibrationManager(this, this.auditLog);
        this.performanceProfile = new PerformanceProfile(this, this.configManager);
        this.knockbackTracker = new KnockbackTracker(this.configManager, this.profileManager);
        this.knockbackSyncService = new KnockbackSyncService(this, this.knockbackTracker);
        this.violationFileLogger = new com.skripted.sentinelcore.logging.ViolationFileLogger(this, this.configManager);
        this.checkRegistry = new CheckRegistry(
                this.configManager,
                this.profileManager,
                this.punishmentService,
                this.performanceProfile,
                new CheckProfiler(),
                this.violationFileLogger
        );
        registerChecks();
        this.checkRegistry.enable();

        this.clientBrandTracker = new ClientBrandTracker(this, this.profileManager);
        this.clientBrandTracker.register();

        boolean packetEventsReady;
        try {
            packetEventsReady = PacketEvents.getAPI() != null && PacketEvents.getAPI().isInitialized();
        } catch (Throwable t) {
            // packetevents jar not present on the classpath at all.
            packetEventsReady = false;
        }
        if (packetEventsReady) {
            this.packetMovementListener = new PacketMovementListener(this.profileManager);
            PacketEvents.getAPI().getEventManager().registerListener(this.packetMovementListener);
        } else {
            getLogger().warning("packetevents not found - packet movement analysis is disabled.");
        }

        this.profileGui = new ProfileGui(this.profileManager);
        Bukkit.getPluginManager().registerEvents(
                new DetectionListener(this.checkRegistry, this.profileManager, this.configManager,
                        this.calibrationManager, this.knockbackTracker, this.knockbackSyncService), this);
        Bukkit.getPluginManager().registerEvents(new ProfileGuiListener(this.profileGui), this);
        Bukkit.getPluginManager().registerEvents(
                new SessionListener(this.checkRegistry, this.profileManager, this.alertService, this.languageManager,
                        this.calibrationManager, this.configManager, this.knockbackTracker), this);

        PluginCommand command = getCommand("ac");
        if (command == null) {
            throw new IllegalStateException("plugin.yml is missing the ac command declaration");
        }
        AntiCheatCommand antiCheatCommand = new AntiCheatCommand(this);
        command.setExecutor(antiCheatCommand);
        command.setTabCompleter(antiCheatCommand);

        scheduleTasks();
        getLogger().info("SentinelCore enabled with checks: " + this.checkRegistry.checks().stream()
                .map(check -> check.id())
                .collect(Collectors.joining(", ")) + ".");
    }

    @Override
    public void onDisable() {
        cancelTasks();
        if (this.clientBrandTracker != null) {
            this.clientBrandTracker.unregister();
        }
        if (this.packetMovementListener != null) {
            try {
                if (PacketEvents.getAPI() != null && PacketEvents.getAPI().isInitialized()) {
                    PacketEvents.getAPI().getEventManager().unregisterListener(this.packetMovementListener);
                }
            } catch (Throwable t) {
                // packetevents already unloaded/shutting down - nothing left to unregister from.
            }
            this.packetMovementListener = null;
        }
        if (this.calibrationManager != null) {
            this.calibrationManager.cancelAll("server shutdown");
        }
        if (this.calibrationService != null) {
            this.calibrationService.persist();
        }
        if (this.checkRegistry != null) {
            this.checkRegistry.disable();
            this.checkRegistry.violationLedger().clear();
        }
        if (this.profileGui != null) {
            this.profileGui.clear();
        }
        if (this.profileManager != null) {
            this.profileManager.clear();
        }
        if (this.languageManager != null) {
            this.languageManager.clear();
        }
        if (this.violationFileLogger != null) {
            this.violationFileLogger.shutdown();
        }
    }

    public void reloadSentinel() {
        this.configManager.reload();
        this.languageManager.reload();
        this.performanceProfile.reload();
        this.checkRegistry.reload();
        if (this.violationFileLogger != null) {
            this.violationFileLogger.reloadConfig();
        }
        scheduleTasks();
    }

    private void registerChecks() {
        this.checkRegistry.register(new BadPacketCheck(this.configManager));
        this.checkRegistry.register(new TimerCheck(this.configManager));
        this.checkRegistry.register(new ReachValidationCheck(this.configManager));
        this.checkRegistry.register(new com.skripted.sentinelcore.check.impl.BlockReachCheck(this.configManager));
        this.checkRegistry.register(new RotationAimCheck(this.configManager, this.calibrationService));
        this.checkRegistry.register(new VerticalMotionCheck(this.configManager));
        this.checkRegistry.register(new FlightCheck(this.configManager));
        this.checkRegistry.register(new GroundSpoofCheck(this.configManager));
        this.checkRegistry.register(new ClickPatternCheck(this.configManager, this.calibrationService));
        this.checkRegistry.register(new MovementEnvelopeCheck(this.configManager));
        this.checkRegistry.register(new StepCheck(this.configManager));
        this.checkRegistry.register(new SpiderCheck(this.configManager));
        this.checkRegistry.register(new JesusCheck(this.configManager));
        this.checkRegistry.register(new FallCheck(this.configManager));
        this.checkRegistry.register(new KnockbackCheck(this.configManager));
        this.checkRegistry.register(new com.skripted.sentinelcore.check.impl.BlinkCheck(this.configManager));
    }

    private void scheduleTasks() {
        cancelTasks();
        long cleanupPeriod = Math.max(20L, this.configManager.stateCleanupIntervalTicks());
        this.maintenanceTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            var onlinePlayerIds = Bukkit.getOnlinePlayers().stream()
                    .map(player -> player.getUniqueId())
                    .collect(Collectors.toSet());
            this.profileManager.retainPlayers(onlinePlayerIds);
            this.checkRegistry.retainPlayers(onlinePlayerIds);
        }, cleanupPeriod, cleanupPeriod);

        long calibrationPeriod = Math.max(1_200L, this.configManager.calibrationIntervalTicks());
        this.calibrationTask = Bukkit.getScheduler().runTaskTimer(this,
                this.calibrationService::recalculate, calibrationPeriod, calibrationPeriod);
    }

    private void cancelTasks() {
        if (this.maintenanceTask != null) {
            this.maintenanceTask.cancel();
            this.maintenanceTask = null;
        }
        if (this.calibrationTask != null) {
            this.calibrationTask.cancel();
            this.calibrationTask = null;
        }
    }
}