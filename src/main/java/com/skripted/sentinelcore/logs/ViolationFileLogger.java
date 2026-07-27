package com.skripted.sentinelcore.logging;

import com.skripted.sentinelcore.SentinelCorePlugin;
import com.skripted.sentinelcore.check.ViolationPipeline;
import com.skripted.sentinelcore.check.ViolationRecord;
import com.skripted.sentinelcore.config.ConfigManager;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Appends every resolved, evidence-bearing {@link ViolationRecord} to a plain-text
 * log file on disk, one line per record, so it can be attached/pasted elsewhere
 * (bug reports, support requests, developer debugging) without staff having to
 * scroll and re-type console history.
 *
 * <p>Writes happen off the main server thread on a dedicated single-thread
 * executor, so this never adds hot-path I/O to movement/combat processing.
 * The file is rotated daily ({@code violations-YYYY-MM-DD.log}) so a single
 * file never grows unbounded across a long-running server.</p>
 */
public final class ViolationFileLogger implements ViolationPipeline {
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter LINE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    private final SentinelCorePlugin plugin;
    private final ConfigManager configManager;
    private final Path directory;
    private final ExecutorService executor;

    private volatile boolean enabled;
    private String currentFileDate;
    private PrintWriter writer;

    public ViolationFileLogger(SentinelCorePlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.directory = plugin.getDataFolder().toPath().resolve(configManager.violationLogDirectory());
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "SentinelCore-ViolationFileLogger");
            thread.setDaemon(true);
            return thread;
        });
        reloadConfig();
    }

    /** Re-reads the enabled flag from config.yml; safe to call on `/ac reload`. */
    public void reloadConfig() {
        this.enabled = this.configManager.violationLogEnabled();
    }

    @Override
    public void accept(ViolationRecord record) {
        if (!this.enabled || record == null || record.evidence() <= 0.0D) {
            return;
        }
        this.executor.execute(() -> writeLine(record));
    }

    private void writeLine(ViolationRecord record) {
        try {
            ensureWriterFor(Instant.ofEpochMilli(record.timestamp()));
            String line = String.format(
                    "[%s] player=%s check=%s VL=%.2f confidence=%.0f%% reportable=%s cancelled=%s %s",
                    LINE_TIMESTAMP.format(Instant.ofEpochMilli(record.timestamp())),
                    record.playerId(),
                    record.checkId(),
                    record.violations(),
                    record.confidence() * 100.0D,
                    record.reportable(),
                    record.cancelAction(),
                    record.detail() == null ? "" : record.detail()
            );
            this.writer.println(line);
            this.writer.flush();
        } catch (UncheckedIOException | IOException exception) {
            this.plugin.getLogger().log(Level.WARNING, "Failed to write violation log entry", exception);
        }
    }

    private void ensureWriterFor(Instant timestamp) throws IOException {
        String fileDate = FILE_DATE.format(timestamp);
        if (fileDate.equals(this.currentFileDate) && this.writer != null) {
            return;
        }

        if (this.writer != null) {
            this.writer.close();
        }

        Files.createDirectories(this.directory);
        Path file = this.directory.resolve("violations-" + fileDate + ".log");
        this.writer = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND));
        this.currentFileDate = fileDate;
    }

    /** Flushes and closes the current file, then stops accepting further writes. */
    public void shutdown() {
        this.executor.execute(() -> {
            if (this.writer != null) {
                this.writer.close();
            }
        });
        this.executor.shutdown();
        try {
            if (!this.executor.awaitTermination(5, TimeUnit.SECONDS)) {
                this.executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            this.executor.shutdownNow();
        }
    }
}
