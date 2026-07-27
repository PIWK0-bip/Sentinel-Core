package com.skripted.sentinelcore.language;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class LanguageManager {
    private static final String DEFAULT_LANGUAGE = "en_US";

    /**
     * Maps the short ISO codes a server owner or player would actually type
     * ("pl", "en", "de", ...) onto the full languages/xx_XX.yml bundle name.
     * This is what makes `/ac language pl` and `settings.language: "pl"`
     * work, instead of requiring the full "pl_PL" form everywhere.
     */
    private static final Map<String, String> SHORT_CODE_ALIASES = Map.ofEntries(
            Map.entry("en", "en_US"), Map.entry("pl", "pl_PL"), Map.entry("es", "es_ES"),
            Map.entry("de", "de_DE"), Map.entry("fr", "fr_FR"), Map.entry("pt", "pt_BR"),
            Map.entry("ru", "ru_RU"), Map.entry("it", "it_IT"), Map.entry("tr", "tr_TR"),
            Map.entry("zh", "zh_CN"), Map.entry("ja", "ja_JP"), Map.entry("ko", "ko_KR"),
            Map.entry("ar", "ar_SA")
    );

    /**
     * Locale codes we'd support IF a matching languages/xx_XX.yml is ever
     * bundled with the plugin. Whether one is actually usable right now is
     * decided by {@link #load()} by checking which of these resources
     * genuinely exist in the jar - NOT by this list alone. That's the fix:
     * previously every one of these was treated as "supported" regardless of
     * whether a translation file existed, so selecting e.g. "pl_PL" reported
     * success and then silently kept showing English forever, and every
     * startup wasted time trying (and failing) to extract 11 resources that
     * don't exist in the jar.
     */
    private static final Set<String> CANDIDATE_LANGUAGES = Set.of(
            "en_US", "pl_PL", "es_ES", "de_DE", "fr_FR", "pt_BR", "ru_RU",
            "it_IT", "tr_TR", "zh_CN", "ja_JP", "ko_KR", "ar_SA"
    );

    private final JavaPlugin plugin;
    private final com.skripted.sentinelcore.config.ConfigManager configManager;
    private final Map<String, YamlConfiguration> bundles = new HashMap<>();
    private final Map<UUID, String> playerLanguages = new HashMap<>();

    public LanguageManager(JavaPlugin plugin, com.skripted.sentinelcore.config.ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
    }

    public void load() {
        this.bundles.clear();
        for (String language : CANDIDATE_LANGUAGES) {
            String resourcePath = "languages/" + language + ".yml";

            // Only attempt extraction for languages actually bundled in the jar -
            // this is what stops the "Unable to extract..." warning spam for every
            // language that doesn't have a translation file yet.
            if (this.plugin.getResource(resourcePath) == null) {
                continue;
            }

            File file = new File(this.plugin.getDataFolder(), resourcePath);
            if (!file.isFile()) {
                try {
                    this.plugin.saveResource(resourcePath, false);
                } catch (Exception exception) {
                    this.plugin.getLogger().warning("Unable to extract SentinelCore language " + language + ": " + exception.getMessage());
                    continue;
                }
            }
            if (file.isFile()) {
                this.bundles.put(language, YamlConfiguration.loadConfiguration(file));
            }
        }

        if (!this.bundles.containsKey(DEFAULT_LANGUAGE)) {
            this.plugin.getLogger().severe("Default language bundle " + DEFAULT_LANGUAGE
                    + " failed to load - all messages will fall back to hardcoded English defaults.");
        }
    }

    public void reload() {
        for (String language : new LinkedHashSet<>(this.bundles.keySet())) {
            File file = new File(this.plugin.getDataFolder(), "languages/" + language + ".yml");
            if (file.isFile()) {
                this.bundles.put(language, YamlConfiguration.loadConfiguration(file));
            }
        }
    }

    /**
     * @return true only if {@code language} is both a recognized locale code AND actually
     *         has a loaded translation bundle - selecting a language with no bundle now
     *         fails clearly instead of silently doing nothing.
     */
    public boolean setLanguage(UUID playerId, String language) {
        String normalized = normalize(language);
        if (normalized.isEmpty() || !this.bundles.containsKey(normalized)) {
            return false;
        }

        this.playerLanguages.put(playerId, normalized);
        return true;
    }

    public void clear() {
        this.playerLanguages.clear();
    }

    public void removePlayer(UUID playerId) {
        this.playerLanguages.remove(playerId);
    }

    /** Only languages that actually have a loaded translation bundle right now. */
    public Set<String> supportedLanguages() {
        return Collections.unmodifiableSet(this.bundles.keySet());
    }

    /**
     * The server-wide default bundle, resolved from {@code settings.language}
     * in config.yml (short or full code) every time it's needed, so an
     * `/ac reload` picks up a config-file edit without a restart. Falls back
     * to {@link #DEFAULT_LANGUAGE} if the configured value doesn't resolve
     * to any bundle that's actually loaded.
     */
    private String configuredDefault() {
        String configured = normalize(this.configManager.defaultLanguage());
        return this.bundles.containsKey(configured) ? configured : DEFAULT_LANGUAGE;
    }

    public String message(CommandSender recipient, String key, String fallback, Map<String, String> replacements) {
        String language = recipient instanceof org.bukkit.entity.Player player
                ? this.playerLanguages.getOrDefault(player.getUniqueId(), configuredDefault())
                : configuredDefault();
        String value = bundle(language).getString(key, bundle(DEFAULT_LANGUAGE).getString(key, fallback));
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            value = value.replace("{" + entry.getKey() + "}", entry.getValue());
        }
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    public String message(CommandSender recipient, String key, String fallback) {
        return message(recipient, key, fallback, Map.of());
    }

    private YamlConfiguration bundle(String language) {
        YamlConfiguration found = this.bundles.get(language);
        if (found != null) {
            return found;
        }
        YamlConfiguration fallback = this.bundles.get(DEFAULT_LANGUAGE);
        if (fallback != null) {
            return fallback;
        }
        // Absolute last resort: an empty config, so getString(key, fallback) below
        // always has something non-null to call rather than risking an NPE.
        return new YamlConfiguration();
    }

    private String normalize(String language) {
        if (language == null) {
            return "";
        }
        String trimmed = language.trim();

        // Short form ("pl", "en", "de", case-insensitive) - resolved via the alias
        // table above. This is what makes `/ac language pl` and `settings.language: "pl"` work.
        if (trimmed.matches("[A-Za-z]{2}")) {
            return SHORT_CODE_ALIASES.getOrDefault(trimmed.toLowerCase(Locale.ROOT), "");
        }

        // Full form ("pl_PL", "pl-PL", ...).
        String normalized = trimmed.replace('-', '_');
        if (!normalized.matches("[A-Za-z]{2}_[A-Za-z]{2}")) {
            return "";
        }
        return normalized.substring(0, 2).toLowerCase(Locale.ROOT)
                + "_" + normalized.substring(3, 5).toUpperCase(Locale.ROOT);
    }
}