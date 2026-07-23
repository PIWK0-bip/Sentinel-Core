package com.skripted.sentinelcore.calibration;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.logging.Logger;

/**
 * Append-only, human-readable record of every automatic calibration change.
 * Every adjustment {@link GlobalCalibrationService} makes is written here
 * with the sample size, distinct player count, and old/new value that
 * justified it, so an admin can always answer "why did this threshold
 * change" without having to trust the plugin blindly.
 */
public final class CalibrationAuditLog {
    private static final int MAX_RECENT_IN_MEMORY = 200;

    private final Path logFile;
    private final Logger logger;
    private final Deque<String> recent = new ArrayDeque<>();

    public CalibrationAuditLog(JavaPlugin plugin) {
        this.logger = plugin.getLogger();
        this.logFile = plugin.getDataFolder().toPath().resolve("calibration-audit.log");
    }

    public void record(String message) {
        String line = "[" + Instant.now() + "] " + message;

        synchronized (this.recent) {
            this.recent.addLast(line);
            while (this.recent.size() > MAX_RECENT_IN_MEMORY) {
                this.recent.removeFirst();
            }
        }

        try {
            Files.createDirectories(this.logFile.getParent());
            Files.writeString(this.logFile, line + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException exception) {
            this.logger.warning("Unable to write SentinelCore calibration audit entry: " + exception.getMessage());
        }
    }

    public List<String> recent() {
        synchronized (this.recent) {
            return List.copyOf(this.recent);
        }
    }
}
