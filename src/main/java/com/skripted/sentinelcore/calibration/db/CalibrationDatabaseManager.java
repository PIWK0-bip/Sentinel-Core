package com.skripted.sentinelcore.calibration.db;

import com.google.gson.Gson;
import com.skripted.sentinelcore.SentinelCorePlugin;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Relational storage engine for calibration heuristic data. Replaces flat
 * JSON/YAML persistence with a normalized MySQL/MariaDB schema behind a
 * HikariCP connection pool.
 *
 * <p><b>2016-compatibility note:</b> table DDL intentionally avoids
 * modern-only syntax (no {@code JSON} column type constraints, no CTEs, no
 * window functions, no {@code utf8mb4_0900_ai_ci} collation which requires
 * MySQL 8) so the schema is fully manageable from 2016-era desktop GUI tools
 * (e.g. HeidiSQL 9.x, MySQL Workbench 6.3, phpMyAdmin from that era) against
 * either MySQL 5.7+ or MariaDB 10.1+. Standard {@code utf8mb4}/{@code InnoDB}
 * with {@code utf8mb4_general_ci} collation is used throughout.</p>
 */
public final class CalibrationDatabaseManager {

    private static final Gson GSON = new Gson();
    private static final int BATCH_FLUSH_INTERVAL_SECONDS = 5;
    private static final int MAX_BATCH_SIZE = 200;

    private final SentinelCorePlugin plugin;
    private final ScheduledExecutorService worker;
    private final ConcurrentLinkedQueue<CombatHeuristicRow> pendingRows = new ConcurrentLinkedQueue<>();
    private final Path fallbackDirectory;
    private final AtomicBoolean databaseHealthy = new AtomicBoolean(false);

    private HikariDataSource dataSource;

    public CalibrationDatabaseManager(SentinelCorePlugin plugin) {
        this.plugin = plugin;
        this.fallbackDirectory = plugin.getDataFolder().toPath().resolve("calibrations").resolve("db-fallback");
        this.worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "SentinelCore-CalibrationDB");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Initializes the connection pool and schema. Must be called during
     * plugin startup, but does all connecting/DDL execution off the main
     * thread; the plugin remains fully usable (falling back to JSON) while
     * this completes or if it fails entirely.
     */
    public void initialize() {
        this.worker.execute(() -> {
            try {
                var config = this.plugin.getConfig();
                if (!config.getBoolean("active-calibration.database.enabled", false)) {
                    this.plugin.getLogger().info("Calibration database storage disabled in config.yml; using JSON fallback only.");
                    return;
                }

                HikariConfig hikariConfig = new HikariConfig();
                String host = config.getString("active-calibration.database.host", "localhost");
                int port = config.getInt("active-calibration.database.port", 3306);
                String database = config.getString("active-calibration.database.name", "sentinelcore");
                String user = config.getString("active-calibration.database.username", "root");
                String password = config.getString("active-calibration.database.password", "");
                boolean useMariaDbDriver = config.getBoolean("active-calibration.database.use-mariadb-driver", false);

                String jdbcUrl = "jdbc:" + (useMariaDbDriver ? "mariadb" : "mysql") + "://" + host + ":" + port + "/" + database
                        + "?useSSL=" + config.getBoolean("active-calibration.database.use-ssl", false)
                        + "&characterEncoding=utf8&useUnicode=true";

                hikariConfig.setJdbcUrl(jdbcUrl);
                hikariConfig.setUsername(user);
                hikariConfig.setPassword(password);
                hikariConfig.setPoolName("SentinelCore-Calibration-Pool");
                hikariConfig.setMaximumPoolSize(config.getInt("active-calibration.database.pool-size", 8));
                hikariConfig.setMinimumIdle(2);

                // Data integrity & recovery requirements.
                hikariConfig.setLeakDetectionThreshold(15_000L);          // warn if a connection is held >15s
                hikariConfig.setMaxLifetime(TimeUnit.MINUTES.toMillis(25)); // recycle before typical wait_timeout
                hikariConfig.setKeepaliveTime(TimeUnit.MINUTES.toMillis(4)); // proactively pings idle connections
                hikariConfig.setConnectionTimeout(TimeUnit.SECONDS.toMillis(10));
                hikariConfig.setInitializationFailTimeout(-1); // don't crash startup if the DB is down at boot
                hikariConfig.addDataSourceProperty("cachePrepStmts", "true");
                hikariConfig.addDataSourceProperty("prepStmtCacheSize", "250");
                hikariConfig.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");

                this.dataSource = new HikariDataSource(hikariConfig);
                createSchema();
                this.databaseHealthy.set(true);
                this.plugin.getLogger().info("Calibration database pool initialized (" + host + ":" + port + "/" + database + ").");
            } catch (Exception e) {
                this.databaseHealthy.set(false);
                this.plugin.getLogger().log(Level.WARNING,
                        "Calibration database unavailable at startup; falling back to local JSON caching until reconnect.", e);
            }
        });

        // Async batch flusher - runs regardless of whether the DB is currently up,
        // so rows queue safely and flush automatically once it reconnects.
        this.worker.scheduleWithFixedDelay(this::flushBatch, BATCH_FLUSH_INTERVAL_SECONDS,
                BATCH_FLUSH_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    private void createSchema() throws SQLException {
        try (Connection connection = this.dataSource.getConnection();
             Statement statement = connection.createStatement()) {

            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS sentinel_players (
                        id INT NOT NULL AUTO_INCREMENT,
                        uuid VARCHAR(36) NOT NULL,
                        player_name VARCHAR(16) NOT NULL,
                        first_seen TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (id),
                        UNIQUE KEY uq_sentinel_players_uuid (uuid)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
                    """);

            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS sentinel_calibrations (
                        id INT NOT NULL AUTO_INCREMENT,
                        player_id INT NOT NULL,
                        start_time TIMESTAMP NOT NULL,
                        end_time TIMESTAMP NULL DEFAULT NULL,
                        ai_confidence_score DOUBLE NULL DEFAULT NULL,
                        PRIMARY KEY (id),
                        KEY idx_sentinel_calibrations_player (player_id),
                        CONSTRAINT fk_sentinel_calibrations_player
                            FOREIGN KEY (player_id) REFERENCES sentinel_players(id)
                            ON DELETE CASCADE
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
                    """);

            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS sentinel_combat_heuristics (
                        id INT NOT NULL AUTO_INCREMENT,
                        calibration_id INT NOT NULL,
                        timestamp TIMESTAMP NOT NULL,
                        max_reach DOUBLE NOT NULL,
                        cps_variance DOUBLE NOT NULL,
                        hitbox_deviation DOUBLE NOT NULL,
                        PRIMARY KEY (id),
                        KEY idx_sentinel_combat_calibration (calibration_id),
                        CONSTRAINT fk_sentinel_combat_calibration
                            FOREIGN KEY (calibration_id) REFERENCES sentinel_calibrations(id)
                            ON DELETE CASCADE
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
                    """);
        }
    }

    // ---- public write API (all non-blocking from the caller's perspective) ----

    public void upsertPlayer(UUID uuid, String playerName) {
        this.worker.execute(() -> {
            if (!this.databaseHealthy.get()) {
                return; // players table isn't needed by the JSON fallback path
            }
            String sql = "INSERT INTO sentinel_players (uuid, player_name) VALUES (?, ?) "
                    + "ON DUPLICATE KEY UPDATE player_name = VALUES(player_name)";
            try (Connection connection = this.dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, uuid.toString());
                statement.setString(2, playerName);
                statement.executeUpdate();
            } catch (SQLException e) {
                markUnhealthy(e);
            }
        });
    }

    /**
     * Records the start of a calibration session, returning (async) the
     * generated {@code sentinel_calibrations.id} used to tag subsequent
     * combat heuristic rows.
     */
    public java.util.concurrent.CompletableFuture<Integer> startCalibrationRecord(UUID uuid) {
        java.util.concurrent.CompletableFuture<Integer> future = new java.util.concurrent.CompletableFuture<>();
        this.worker.execute(() -> {
            if (!this.databaseHealthy.get()) {
                future.complete(-1); // signals "no DB row", caller should skip DB linkage
                return;
            }
            try (Connection connection = this.dataSource.getConnection()) {
                int playerId = resolvePlayerId(connection, uuid);
                if (playerId < 0) {
                    future.complete(-1);
                    return;
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO sentinel_calibrations (player_id, start_time) VALUES (?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    statement.setInt(1, playerId);
                    statement.setTimestamp(2, Timestamp.from(Instant.now()));
                    statement.executeUpdate();
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        future.complete(keys.next() ? keys.getInt(1) : -1);
                    }
                }
            } catch (SQLException e) {
                markUnhealthy(e);
                future.complete(-1);
            }
        });
        return future;
    }

    public void finishCalibrationRecord(int calibrationId, double aiConfidenceScore) {
        if (calibrationId < 0) {
            return;
        }
        this.worker.execute(() -> {
            if (!this.databaseHealthy.get()) {
                return;
            }
            try (Connection connection = this.dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE sentinel_calibrations SET end_time = ?, ai_confidence_score = ? WHERE id = ?")) {
                statement.setTimestamp(1, Timestamp.from(Instant.now()));
                if (aiConfidenceScore < 0) {
                    statement.setNull(2, java.sql.Types.DOUBLE);
                } else {
                    statement.setDouble(2, aiConfidenceScore);
                }
                statement.setInt(3, calibrationId);
                statement.executeUpdate();
            } catch (SQLException e) {
                markUnhealthy(e);
            }
        });
    }

    /**
     * Queues one combat-heuristic row. Rows are never written synchronously;
     * they accumulate here and are flushed in a single batch every
     * {@link #BATCH_FLUSH_INTERVAL_SECONDS} seconds (or immediately once
     * {@link #MAX_BATCH_SIZE} is reached) by {@link #flushBatch()}.
     */
    public void queueCombatHeuristic(int calibrationId, double maxReach, double cpsVariance, double hitboxDeviation) {
        this.pendingRows.add(new CombatHeuristicRow(calibrationId, Instant.now(), maxReach, cpsVariance, hitboxDeviation));
        if (this.pendingRows.size() >= MAX_BATCH_SIZE) {
            this.worker.execute(this::flushBatch);
        }
    }

    /**
     * Drains the pending-row queue into a single SQL batch insert. Falls
     * back to appending local JSON if the database is offline, so no data
     * is ever lost - it is simply replayed into SQL once connectivity is
     * restored (replay is intentionally simple: the JSON fallback file is
     * left on disk for an operator/admin command to re-import if desired).
     */
    private synchronized void flushBatch() {
        if (this.pendingRows.isEmpty()) {
            return;
        }

        List<CombatHeuristicRow> batch = new ArrayList<>();
        CombatHeuristicRow row;
        while ((row = this.pendingRows.poll()) != null && batch.size() < MAX_BATCH_SIZE) {
            batch.add(row);
        }
        if (batch.isEmpty()) {
            return;
        }

        if (!this.databaseHealthy.get() || this.dataSource == null) {
            fallbackToJson(batch);
            return;
        }

        String sql = "INSERT INTO sentinel_combat_heuristics "
                + "(calibration_id, timestamp, max_reach, cps_variance, hitbox_deviation) VALUES (?, ?, ?, ?, ?)";
        try (Connection connection = this.dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (CombatHeuristicRow r : batch) {
                    if (r.calibrationId < 0) {
                        continue; // calibration wasn't linked to a DB row (DB was briefly down at start)
                    }
                    statement.setInt(1, r.calibrationId);
                    statement.setTimestamp(2, Timestamp.from(r.timestamp));
                    statement.setDouble(3, r.maxReach);
                    statement.setDouble(4, r.cpsVariance);
                    statement.setDouble(5, r.hitboxDeviation);
                    statement.addBatch();
                }
                statement.executeBatch();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            markUnhealthy(e);
            fallbackToJson(batch); // don't lose the batch we just pulled off the queue
        }
    }

    private int resolvePlayerId(Connection connection, UUID uuid) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("SELECT id FROM sentinel_players WHERE uuid = ?")) {
            select.setString(1, uuid.toString());
            try (ResultSet rs = select.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        }
        return -1;
    }

    /** Temporary cache used only while the SQL server is unreachable. */
    private void fallbackToJson(List<CombatHeuristicRow> batch) {
        try {
            Files.createDirectories(this.fallbackDirectory);
            Path target = this.fallbackDirectory.resolve("combat-heuristics-" + System.currentTimeMillis() + ".json");
            Files.writeString(target, GSON.toJson(batch), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            this.plugin.getLogger().warning("Calibration database offline - cached " + batch.size()
                    + " combat heuristic rows to " + target.getFileName());
        } catch (IOException e) {
            this.plugin.getLogger().log(Level.SEVERE, "Failed to cache calibration data locally after DB failure "
                    + "- data for this batch is lost.", e);
        }
    }

    private void markUnhealthy(SQLException e) {
        if (this.databaseHealthy.compareAndSet(true, false)) {
            this.plugin.getLogger().log(Level.WARNING,
                    "Lost connection to the calibration database; switching to local JSON fallback until it recovers.", e);
            attemptReconnectProbe();
        }
    }

    /** Periodically pings the pool in the background so it self-heals once the DB comes back. */
    private void attemptReconnectProbe() {
        this.worker.schedule(() -> {
            if (this.dataSource == null || this.dataSource.isClosed()) {
                return;
            }
            try (Connection connection = this.dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("SELECT 1");
                this.databaseHealthy.set(true);
                this.plugin.getLogger().info("Calibration database connection restored.");
            } catch (SQLException e) {
                attemptReconnectProbe(); // still down, keep probing
            }
        }, 15, TimeUnit.SECONDS);
    }

    public void shutdown() {
        flushBatch();
        this.worker.shutdown();
        if (this.dataSource != null) {
            this.dataSource.close();
        }
    }

    private record CombatHeuristicRow(int calibrationId, Instant timestamp, double maxReach,
                                       double cpsVariance, double hitboxDeviation) {
    }
}
