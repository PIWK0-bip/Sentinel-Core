package com.skripted.sentinelcore.calibration;

import com.skripted.sentinelcore.SentinelCorePlugin;
import com.skripted.sentinelcore.calibration.ai.AIHttpClient;
import com.skripted.sentinelcore.calibration.db.CalibrationDatabaseManager;
import com.skripted.sentinelcore.calibration.heuristic.HeuristicEngine;
import com.skripted.sentinelcore.calibration.ui.HotbarPacketUI;
import com.skripted.sentinelcore.calibration.world.CalibrationWorldHandler;
import com.skripted.sentinelcore.profile.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.scheduler.BukkitRunnable;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manages active calibration runs for one or more players.
 *
 * <p>Full pipeline for a single target:</p>
 * <ol>
 *   <li>An isolated void world is generated ({@link CalibrationWorldHandler}), the
 *       target is teleported in and hard-frozen for a 1-minute init phase.</li>
 *   <li>Once active: standard {@code CheckRegistry} enforcement is bypassed, quarantine
 *       rules lock down gamemode/drop/commands ({@link QuarantineListener}), a packet-only
 *       durability countdown renders on their hotbar ({@link HotbarPacketUI}), and every
 *       movement/click/reach observation is analyzed by {@link HeuristicEngine} while the
 *       legacy per-class {@link CalibrationSession} keeps computing movement baselines.</li>
 *   <li>On completion: heuristics are exported to JSON, optionally scored by
 *       {@link AIHttpClient}, everything is persisted to {@link CalibrationDatabaseManager},
 *       baselines are written back into {@code config.yml}, a partial config reload applies
 *       the new weights live, and the isolated world is torn down and deleted from disk.</li>
 * </ol>
 */
public final class ActiveCalibrationManager implements QuarantineListener.CalibrationMembership {

    // Duration is now read from config.yml (active-calibration.session-duration-ticks)
    // in the constructor below - see maxCalibrationTicks/calibrationDurationMillis.
    // Previously hardcoded to 72_000 (1 hour) and NOT actually driven by any config value.
    private static final int CHECK_INTERVAL_TICKS = 40;             // normal completion-checker cadence
    private static final int CHUNK_WAIT_TIGHT_INTERVAL_TICKS = 15;  // "scale down to 15 ticks" while waiting on chunks
    private static final long INIT_FREEZE_MILLIS = 60_000L;         // strict 1-minute init phase
    private static final long INIT_FREEZE_EXTENSION_MILLIS = 60_000L;

    private enum Phase { PROVISIONING_WORLD, INITIALIZING, ACTIVE, FINALIZING }

    private final SentinelCorePlugin plugin;
    private final Logger logger;
    private final CalibrationAuditLog auditLog;

    private final CalibrationWorldHandler worldHandler;
    private final HotbarPacketUI hotbarUI;
    private final HeuristicEngine heuristicEngine;
    private final AIHttpClient aiHttpClient;
    private final CalibrationDatabaseManager databaseManager;
    private final QuarantineListener quarantineListener;

    /** Read once from config.yml at startup; see {@code active-calibration.session-duration-ticks}. */
    private final int maxCalibrationTicks;
    private final long calibrationDurationMillis;

    private final Map<UUID, CalibrationSession> activeSessions = new ConcurrentHashMap<>();
    private final Map<UUID, CalibrationRuntime> runtimes = new ConcurrentHashMap<>();
    private final Map<UUID, BossBar> bossBars = new ConcurrentHashMap<>();
    private final Set<UUID> bypassedPlayers = ConcurrentHashMap.newKeySet();
    /** Players whose *next* gamemode change was triggered by the plugin itself, not the player - see {@link #setGameModeInternally}. */
    private final Set<UUID> internalGameModeChanges = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<String> telemetryQueue = new ConcurrentLinkedQueue<>();

    public ActiveCalibrationManager(SentinelCorePlugin plugin, CalibrationAuditLog auditLog) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.auditLog = auditLog;

        this.worldHandler = new CalibrationWorldHandler(plugin);
        this.hotbarUI = new HotbarPacketUI(plugin);
        this.heuristicEngine = new HeuristicEngine(plugin);
        this.aiHttpClient = new AIHttpClient(plugin);
        this.databaseManager = new CalibrationDatabaseManager(plugin);
        this.databaseManager.initialize();

        this.quarantineListener = new QuarantineListener(this, this::onQuarantineViolation);
        Bukkit.getPluginManager().registerEvents(this.quarantineListener, plugin);

        this.maxCalibrationTicks = plugin.getConfigManager().activeCalibrationSessionDurationTicks();
        this.calibrationDurationMillis = this.maxCalibrationTicks * 50L;

        startCompletionChecker();
        startTelemetryPump();
    }

    // ---- public API ----

    /**
     * Starts a calibration session for one or more players. Each target
     * gets its own isolated void world, so targets are fully independent
     * of each other even if calibrated in the same batch.
     */
    public List<String> startCalibration(String adminName, List<UUID> targets) {
        List<String> started = new ArrayList<>();
        for (UUID targetId : targets) {
            Player player = Bukkit.getPlayer(targetId);
            if (player == null || !player.isOnline()) {
                continue;
            }
            if (this.activeSessions.containsKey(targetId) || this.runtimes.containsKey(targetId)) {
                continue; // already calibrating
            }

            CalibrationSession session = new CalibrationSession(targetId);
            this.activeSessions.put(targetId, session);
            this.bypassedPlayers.add(targetId);

            CalibrationRuntime runtime = new CalibrationRuntime(targetId, adminName);
            runtime.phase = Phase.PROVISIONING_WORLD;
            runtime.startedAtMillis = System.currentTimeMillis();
            this.runtimes.put(targetId, runtime);

            showBossBarToServer(targetId, player.getName());

            PlayerProfile profile = this.plugin.getProfileManager().getOrCreate(targetId);
            profile.setBypass(true);

            player.sendMessage("§8[§bSentinel§3Core§8] §7You are now being calibrated. Play normally for the next hour.");
            started.add(player.getName());

            this.auditLog.record("CALIBRATION START " + targetId + " (" + player.getName() + ") by " + adminName);
            this.logger.info("Calibration started for " + player.getName() + " by " + adminName);
            telemetry("Provisioning isolated world for §f" + player.getName());

            this.databaseManager.upsertPlayer(targetId, player.getName());
            this.databaseManager.startCalibrationRecord(targetId)
                    .thenAccept(dbId -> runtime.dbCalibrationId = dbId);

            provisionWorld(player, runtime);
        }
        return started;
    }

    /**
     * Accepts a raw movement observation from the detection listener.
     * Only applies when the player has an active calibration session, and
     * only feeds the {@link HeuristicEngine} once the session has left the
     * frozen initialization phase.
     */
    public void feedMovement(Player player, double deltaX, double deltaY, double deltaZ,
                             long elapsedMillis, boolean onGround, boolean wasOnGround,
                             boolean onSlab, boolean onStairs) {
        UUID id = player.getUniqueId();
        CalibrationSession session = this.activeSessions.get(id);
        if (session == null) {
            return;
        }
        CalibrationRuntime runtime = this.runtimes.get(id);
        if (runtime == null || runtime.phase != Phase.ACTIVE) {
            return; // frozen / still initializing - don't pollute baselines with the freeze state
        }

        double hDist = Math.hypot(deltaX, deltaZ);
        double vVel = deltaY;

        MovementSnapshot snapshot = new MovementSnapshot(
                System.currentTimeMillis(),
                deltaX, deltaY, deltaZ, hDist, vVel,
                onGround, wasOnGround,
                player.isInWater() || player.isInWaterOrRainOrBubbleColumn(),
                player.isInLava(),
                onSlab, onStairs,
                isClimbable(player),
                vVel > 0.08D && wasOnGround && !onGround,
                vVel < -0.05D && !onGround,
                player.isInsideVehicle(),
                player.isGliding(),
                player.isRiptiding(),
                player.isSwimming(),
                elapsedMillis
        );
        session.accept(snapshot);
        this.heuristicEngine.recordMovement(id, deltaX, deltaZ, snapshot.timestamp());

        if (session.isComplete()) {
            finalizeCalibration(id);
        }
    }

    /** Feeds one click observation (call from the attack-swing listener) into the CPS variance tracker. */
    public void feedClick(Player player) {
        CalibrationRuntime runtime = this.runtimes.get(player.getUniqueId());
        if (runtime != null && runtime.phase == Phase.ACTIVE) {
            this.heuristicEngine.recordClick(player.getUniqueId(), System.currentTimeMillis());
        }
    }

    /** Feeds one combat/reach observation into the ray-traced hitbox tracker and queues it for SQL persistence. */
    public void feedReach(UUID playerId, EntityDamageByEntityEvent event) {
        CalibrationRuntime runtime = this.runtimes.get(playerId);
        if (runtime == null || runtime.phase != Phase.ACTIVE) {
            return;
        }
        this.heuristicEngine.recordReach(playerId, event);

        HeuristicEngine.PlayerHeuristics live = this.heuristicEngine.heuristicsFor(playerId);
        var snapshot = live.snapshot(playerId, Bukkit.getOfflinePlayer(playerId).getName());
        this.databaseManager.queueCombatHeuristic(runtime.dbCalibrationId, snapshot.reachMax(),
                snapshot.clickCpsVariance(), hitboxDeviationEstimate(event));
    }

    public boolean isCalibrating(UUID playerId) {
        return this.activeSessions.containsKey(playerId);
    }

    public Set<UUID> activeSessionIds() {
        return Collections.unmodifiableSet(this.activeSessions.keySet());
    }

    public CalibrationSession session(UUID playerId) {
        return this.activeSessions.get(playerId);
    }

    /** Whether a player is currently locked into quarantine rules (frozen init or active phase). */
    @Override
    public boolean isQuarantined(UUID playerId) {
        return this.runtimes.containsKey(playerId) && !this.internalGameModeChanges.contains(playerId);
    }

    /**
     * Changes a quarantined player's gamemode on the plugin's own behalf (e.g. locking
     * them into ADVENTURE on entry) without {@link QuarantineListener} mistaking it for
     * a player-triggered violation and immediately tearing the session down.
     */
    private void setGameModeInternally(Player player, GameMode mode) {
        UUID id = player.getUniqueId();
        this.internalGameModeChanges.add(id);
        try {
            player.setGameMode(mode);
        } finally {
            this.internalGameModeChanges.remove(id);
        }
    }

    public void cancelCalibration(UUID playerId, String reason) {
        this.activeSessions.remove(playerId);
        this.bypassedPlayers.remove(playerId);
        this.hideBossBar(playerId);
        removeBypass(playerId);
        Player quarantined = Bukkit.getPlayer(playerId);
        if (quarantined != null) {
            this.hotbarUI.stop(quarantined);
        }
        this.heuristicEngine.discard(playerId);

        CalibrationRuntime runtime = this.runtimes.remove(playerId);
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            player.sendMessage("§8[§bSentinel§3Core§8] §eCalibration cancelled: " + reason);
            teleportToMainSpawn(player);
        }
        this.auditLog.record("CALIBRATION CANCEL " + playerId + ": " + reason);
        if (runtime != null) {
            this.databaseManager.finishCalibrationRecord(runtime.dbCalibrationId, -1.0D);
            this.worldHandler.releaseCalibrationArea(playerId);
        }
    }

    public void cancelAll(String reason) {
        for (UUID id : List.copyOf(this.activeSessions.keySet())) {
            cancelCalibration(id, reason);
        }
        for (UUID id : List.copyOf(this.runtimes.keySet())) {
            // covers targets still stuck in PROVISIONING_WORLD/INITIALIZING with no session yet
            if (!this.activeSessions.containsKey(id)) {
                this.runtimes.remove(id);
                this.hideBossBar(id);
                this.worldHandler.releaseCalibrationArea(id);
            }
        }
        this.aiHttpClient.shutdown();
        this.databaseManager.shutdown();
    }

    public void removePlayer(UUID playerId) {
        this.activeSessions.remove(playerId);
        this.bypassedPlayers.remove(playerId);
        this.hideBossBar(playerId);
        CalibrationRuntime runtime = this.runtimes.remove(playerId);
        if (runtime != null) {
            // Player disconnected mid-calibration: don't leave their void world orphaned.
            this.worldHandler.releaseCalibrationArea(playerId);
            this.databaseManager.finishCalibrationRecord(runtime.dbCalibrationId, -1.0D);
        }
    }

    // ---- isolated world / state machine ----

    private void provisionWorld(Player player, CalibrationRuntime runtime) {
        this.worldHandler.assignCalibrationArea(player.getUniqueId()).whenComplete((spawnLocation, error) -> {
            if (error != null) {
                this.logger.log(Level.SEVERE, "Failed to assign calibration area for " + player.getName(), error);
                Bukkit.getScheduler().runTask(this.plugin, () ->
                        cancelCalibration(player.getUniqueId(), "failed to assign calibration area"));
                return;
            }

            runtime.world = spawnLocation.getWorld();
            runtime.spawnLocation = spawnLocation;
            runtime.phase = Phase.INITIALIZING;
            runtime.freezeUntilMillis = System.currentTimeMillis() + INIT_FREEZE_MILLIS;

            Bukkit.getScheduler().runTask(this.plugin, () -> {
                if (!player.isOnline()) {
                    cancelCalibration(player.getUniqueId(), "player disconnected during world setup");
                    return;
                }
                player.teleport(spawnLocation);
                setGameModeInternally(player, GameMode.SURVIVAL);
                freeze(player);
                this.hotbarUI.start(player);
                telemetry("§f" + player.getName() + " §7teleported to calibration world, freeze phase started");
            });

            awaitChunkThenActivate(player, runtime, spawnLocation);
        });
    }

    /**
     * Waits for the assigned slot's chunk to finish loading. If it isn't ready yet,
     * this dynamically re-polls at a tighter {@link #CHUNK_WAIT_TIGHT_INTERVAL_TICKS}
     * cadence and extends the freeze window by another 60 seconds so the
     * player is never released into a half-loaded world.
     */
    private void awaitChunkThenActivate(Player player, CalibrationRuntime runtime, Location spawnLocation) {
        World world = spawnLocation.getWorld();
        world.getChunkAtAsync(spawnLocation).whenComplete((chunk, error) -> {
            if (error != null) {
                this.logger.log(Level.WARNING, "Chunk load wait failed for " + player.getName(), error);
            }
            Bukkit.getScheduler().runTask(this.plugin, () -> beginFreezeCountdown(player, runtime));
        });
    }

    private void beginFreezeCountdown(Player player, CalibrationRuntime runtime) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!player.isOnline() || !ActiveCalibrationManager.this.runtimes.containsKey(player.getUniqueId())) {
                    cancel();
                    return;
                }

                boolean chunkLoaded = runtime.world != null && runtime.spawnLocation != null
                        && runtime.world.isChunkLoaded(runtime.spawnLocation.getBlockX() >> 4,
                        runtime.spawnLocation.getBlockZ() >> 4);

                if (!chunkLoaded) {
                    // Not ready: scale the recheck interval down to 15 ticks and extend the freeze.
                    runtime.freezeUntilMillis += INIT_FREEZE_EXTENSION_MILLIS;
                    telemetry("§f" + player.getName() + " §7chunk still loading, extending freeze +60s");
                    Bukkit.getScheduler().runTaskLater(ActiveCalibrationManager.this.plugin, this::run,
                            CHUNK_WAIT_TIGHT_INTERVAL_TICKS);
                    cancel();
                    return;
                }

                if (System.currentTimeMillis() < runtime.freezeUntilMillis) {
                    return; // still within the strict 1-minute init phase, keep polling
                }

                unfreeze(player);
                runtime.phase = Phase.ACTIVE;
                telemetry("§a" + player.getName() + " §7calibration ACTIVE - sampling started");
                cancel();
            }
        }.runTaskTimer(this.plugin, CHUNK_WAIT_TIGHT_INTERVAL_TICKS, CHUNK_WAIT_TIGHT_INTERVAL_TICKS);
    }

    private void onQuarantineViolation(UUID playerId, String reason) {
        this.logger.warning("Quarantine violation by " + playerId + ": " + reason);
        telemetry("§cQuarantine violation §7- tearing down session: " + reason);
        // Immediate async teardown per Requirement 1 ("Strict Quarantine").
        Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () ->
                Bukkit.getScheduler().runTask(this.plugin, () -> cancelCalibration(playerId, "quarantine violation: " + reason)));
    }

    private void freeze(Player player) {
        player.setWalkSpeed(0.0F);
        player.setFlySpeed(0.0F);
        player.setInvulnerable(true);
    }

    private void unfreeze(Player player) {
        player.setWalkSpeed(0.2F);
        player.setFlySpeed(0.1F);
        player.setInvulnerable(false);
    }

    // ---- server-wide "calibration ends in..." bossbar ----

    private void showBossBarToServer(UUID playerId, String targetName) {
        BossBar bar = BossBar.bossBar(
                bossBarTitle(targetName, this.calibrationDurationMillis),
                1.0f,
                BossBar.Color.YELLOW,
                BossBar.Overlay.NOTCHED_10);
        this.bossBars.put(playerId, bar);
        for (Player online : Bukkit.getOnlinePlayers()) {
            online.showBossBar(bar);
        }
    }

    /** Refreshes title/progress for every active bossbar and picks up any player who joined mid-session. */
    private void refreshBossBars() {
        for (Map.Entry<UUID, BossBar> entry : this.bossBars.entrySet()) {
            CalibrationRuntime runtime = this.runtimes.get(entry.getKey());
            if (runtime == null) {
                continue;
            }
            BossBar bar = entry.getValue();
            long elapsed = System.currentTimeMillis() - runtime.startedAtMillis;
            long remaining = Math.max(0L, this.calibrationDurationMillis - elapsed);
            float progress = (float) Math.max(0.0D, Math.min(1.0D, remaining / (double) this.calibrationDurationMillis));

            Player target = Bukkit.getPlayer(entry.getKey());
            String name = target != null ? target.getName() : "player";
            bar.name(bossBarTitle(name, remaining));
            bar.progress(progress);

            for (Player online : Bukkit.getOnlinePlayers()) {
                online.showBossBar(bar);
            }
        }
    }

    private Component bossBarTitle(String targetName, long remainingMillis) {
        long totalSeconds = remainingMillis / 1000L;
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        String legacy = String.format("§8[§bSentinel§3Core§8] §7Calibrating §f%s §7- ends in §e%02d:%02d",
                targetName, minutes, seconds);
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }

    private void hideBossBar(UUID playerId) {
        BossBar bar = this.bossBars.remove(playerId);
        if (bar == null) {
            return;
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            online.hideBossBar(bar);
        }
    }

    // ---- finalization ----

    private void finalizeCalibration(UUID playerId) {
        CalibrationSession session = this.activeSessions.remove(playerId);
        if (session == null) {
            return;
        }
        this.bypassedPlayers.remove(playerId);
        removeBypass(playerId);

        CalibrationRuntime runtime = this.runtimes.get(playerId);
        if (runtime != null) {
            runtime.phase = Phase.FINALIZING;
        }

        CalibrationResult result = session.compute();
        Player player = Bukkit.getPlayer(playerId);

        if (!result.hasUsableData()) {
            this.auditLog.record("CALIBRATION INSUFFICIENT " + playerId + " (" + session.totalSamples() + " samples)");
            if (player != null) {
                player.sendMessage("§8[§bSentinel§3Core§8] §cCalibration completed but insufficient data (" + session.totalSamples() + " samples).");
            }
            teardownAndRelease(playerId, -1.0D);
            return;
        }

        persistResult(playerId, result);

        String playerName = player != null ? player.getName() : Bukkit.getOfflinePlayer(playerId).getName();
        this.heuristicEngine.exportToJson(playerId, playerName).whenComplete((path, error) -> {
            if (error != null) {
                this.logger.log(Level.WARNING, "Heuristic JSON export failed for " + playerId, error);
                teardownAndRelease(playerId, -1.0D);
                return;
            }

            telemetry("§f" + playerName + " §7JSON I/O complete: " + path.getFileName());

            String json;
            try {
                json = java.nio.file.Files.readString(path, java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                json = "{}";
            }

            this.aiHttpClient.submit(playerId.toString(), json).whenComplete((score, aiError) -> {
                double confidence = (aiError == null && score.available()) ? score.confidence() : -1.0D;
                if (score != null && score.available()) {
                    telemetry("§f" + playerName + " §7AI confidence score: §b" + confidence);
                } else {
                    telemetry("§f" + playerName + " §7AI scoring unavailable (offline/disabled) - continuing without it");
                }
                teardownAndRelease(playerId, confidence);
            });
        });

        if (player != null) {
            String line = "§8[§bSentinel§3Core§8] §aCalibration complete! §7" + session.totalSamples() + " samples, "
                    + result.classStats().size() + " movement classes.";
            player.sendMessage(line);
        }

        this.auditLog.record("CALIBRATION COMPLETE " + playerId + " samples=" + session.totalSamples()
                + " classes=" + result.classStats().size());
        this.logger.info("Calibration complete for " + playerId + " (" + session.totalSamples() + " samples)");
    }

    private void teardownAndRelease(UUID playerId, double aiConfidence) {
        CalibrationRuntime runtime = this.runtimes.remove(playerId);
        this.hideBossBar(playerId);
        this.heuristicEngine.discard(playerId);

        if (runtime != null) {
            this.databaseManager.finishCalibrationRecord(runtime.dbCalibrationId, aiConfidence);
        }

        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            this.hotbarUI.stop(player);
            unfreeze(player);
            teleportToMainSpawn(player);
        }

        this.worldHandler.releaseCalibrationArea(playerId).whenComplete((ignored, error) -> {
            if (error == null) {
                telemetry("§f" + playerId + " §7calibration slot released");
            }
        });
    }

    private void teleportToMainSpawn(Player player) {
        World mainWorld = Bukkit.getWorlds().get(0);
        player.teleport(mainWorld.getSpawnLocation());
        player.setGameMode(GameMode.SURVIVAL);
    }

    /**
     * Atomically writes finalized baselines back into the live config.yml
     * and triggers a partial reload so {@code CheckRegistry} picks up the
     * new anti-cheat weights instantly, without a server restart.
     */
    private void persistResult(UUID playerId, CalibrationResult result) {
        String basePath = "calibration-results.player-" + playerId.toString();
        Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
            try {
                FileConfiguration config = this.plugin.getConfig();
                config.set(basePath + ".timestamp", result.timestamp());
                config.set(basePath + ".completed", result.completed());
                config.set(basePath + ".total-samples", result.totalSamples());
                config.set(basePath + ".baselines", result.toConfigMap());
                this.plugin.saveConfig();
                this.logger.info("Persisted calibration result for " + playerId);

                // Partial reload: pull the fresh baselines back into the live
                // ConfigManager/CheckRegistry without touching anything else,
                // and without restarting the server.
                Bukkit.getScheduler().runTask(this.plugin, () -> {
                    this.plugin.getConfigManager().reload();
                    this.plugin.getCheckRegistry().reload();
                    telemetry("§aConfig reload applied §7- new baselines are live");
                });
            } catch (Exception e) {
                this.logger.log(Level.WARNING, "Failed to save calibration result for " + playerId, e);
            }
        });
    }

    private void removeBypass(UUID playerId) {
        PlayerProfile profile = this.plugin.getProfileManager().get(playerId);
        if (profile != null) {
            profile.setBypass(false);
        }
    }

    // ---- admin telemetry ----

    private void telemetry(String message) {
        this.telemetryQueue.add(message);
    }

    /** Flushes at most one queued telemetry line per second to holders of sentinelcore.calibrate.admin. */
    private void startTelemetryPump() {
        new BukkitRunnable() {
            @Override
            public void run() {
                String next = telemetryQueue.poll();
                if (next == null) {
                    return;
                }
                String formatted = "§8[§bSentinel§3Core§8-§dCalibration§8] §7" + next;
                for (Player admin : Bukkit.getOnlinePlayers()) {
                    if (admin.hasPermission("sentinelcore.calibrate.admin")) {
                        admin.sendMessage(formatted);
                    }
                }
            }
        }.runTaskTimer(this.plugin, 20L, 20L);
    }

    // ---- helpers ----

    private boolean isClimbable(Player player) {
        Material type = player.getLocation().getBlock().getType();
        return type == Material.LADDER || type == Material.VINE
                || type == Material.SCAFFOLDING || type == Material.TWISTING_VINES
                || type == Material.TWISTING_VINES_PLANT || type == Material.WEEPING_VINES
                || type == Material.WEEPING_VINES_PLANT || type == Material.CAVE_VINES
                || type == Material.CAVE_VINES_PLANT;
    }

    /** Best-effort structural hitbox deviation estimate (blocks) for a single reach sample, used only for DB telemetry. */
    private double hitboxDeviationEstimate(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof org.bukkit.entity.LivingEntity target)) {
            return 0.0D;
        }
        Block below = target.getLocation().getBlock().getRelative(BlockFace.DOWN);
        if (below.getBlockData() instanceof Slab || below.getBlockData() instanceof Stairs) {
            return 0.5D;
        }
        return target.isSwimming() ? 0.6D : 0.0D;
    }

    /**
     * Periodic task that checks for sessions that have timed out (hard 1-hour
     * ceiling) or auto-completed.
     */
    private void startCompletionChecker() {
        new BukkitRunnable() {
            private final Map<UUID, Integer> ageTicks = new ConcurrentHashMap<>();

            @Override
            public void run() {
                refreshBossBars();

                for (UUID id : List.copyOf(activeSessions.keySet())) {
                    CalibrationSession session = activeSessions.get(id);
                    if (session == null) {
                        continue;
                    }

                    int age = this.ageTicks.merge(id, CHECK_INTERVAL_TICKS, Integer::sum);
                    if (age >= ActiveCalibrationManager.this.maxCalibrationTicks) {
                        finalizeCalibration(id);
                        this.ageTicks.remove(id);
                        continue;
                    }

                    if (session.isComplete()) {
                        finalizeCalibration(id);
                        this.ageTicks.remove(id);
                    }
                }

                this.ageTicks.keySet().removeIf(id -> !activeSessions.containsKey(id));
            }
        }.runTaskTimer(this.plugin, CHECK_INTERVAL_TICKS, CHECK_INTERVAL_TICKS);
    }

    // ---- slab/stairs detection helpers (unchanged public API used by DetectionListener) ----

    public static boolean isSlab(Player player) {
        Block below = player.getLocation().getBlock().getRelative(BlockFace.DOWN);
        return below.getBlockData() instanceof Slab;
    }

    public static boolean isStairs(Player player) {
        Block below = player.getLocation().getBlock().getRelative(BlockFace.DOWN);
        return below.getBlockData() instanceof Stairs;
    }

    public static boolean detectHalfStep(double deltaY, Player player) {
        if (deltaY <= 0.49D || deltaY >= 0.51D) {
            return false;
        }
        Block below = player.getLocation().getBlock().getRelative(BlockFace.DOWN);
        return below.getBlockData() instanceof Slab || below.getBlockData() instanceof Stairs;
    }

    /** Per-session runtime state for the world/freeze/DB-linkage state machine. */
    private static final class CalibrationRuntime {
        final UUID playerId;
        final String adminName;
        volatile Phase phase = Phase.PROVISIONING_WORLD;
        volatile World world;
        volatile Location spawnLocation;
        volatile long freezeUntilMillis;
        volatile long startedAtMillis;
        volatile int dbCalibrationId = -1;

        CalibrationRuntime(UUID playerId, String adminName) {
            this.playerId = playerId;
            this.adminName = adminName;
        }
    }
}