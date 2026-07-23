package com.skripted.sentinelcore.language;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class LanguageManager {
    private static final String DEFAULT_LANGUAGE = "en_US";
    private static final Set<String> SUPPORTED_LANGUAGES = Set.of(
            "en_US", "pl_PL", "es_ES", "de_DE", "fr_FR", "pt_BR", "ru_RU",
            "it_IT", "tr_TR", "zh_CN", "ja_JP", "ko_KR", "ar_SA"
    );

    private final JavaPlugin plugin;
    private final Map<String, YamlConfiguration> bundles = new HashMap<>();
    private final Map<UUID, String> playerLanguages = new HashMap<>();

    public LanguageManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        this.bundles.clear();
        for (String language : SUPPORTED_LANGUAGES) {
            File file = new File(this.plugin.getDataFolder(), "languages/" + language + ".yml");
            if (!file.isFile()) {
                try {
                    this.plugin.saveResource("languages/" + language + ".yml", false);
                } catch (Exception exception) {
                    this.plugin.getLogger().warning("Unable to extract SentinelCore language " + language + ": " + exception.getMessage());
                    continue;
                }
            }
            if (file.isFile()) {
                this.bundles.put(language, YamlConfiguration.loadConfiguration(file));
            }
        }
        // Always ensure at least the default language is loaded
        if (!this.bundles.containsKey(DEFAULT_LANGUAGE)) {
            File defaultFile = new File(this.plugin.getDataFolder(), "languages/" + DEFAULT_LANGUAGE + ".yml");
            if (defaultFile.isFile()) {
                this.bundles.put(DEFAULT_LANGUAGE, YamlConfiguration.loadConfiguration(defaultFile));
            }
        }
    }

    public void reload() {
        this.bundles.clear();
        for (String language : SUPPORTED_LANGUAGES) {
            File file = new File(this.plugin.getDataFolder(), "languages/" + language + ".yml");
            if (file.isFile()) {
                this.bundles.put(language, YamlConfiguration.loadConfiguration(file));
            }
        }
    }

    public boolean setLanguage(UUID playerId, String language) {
        String normalized = normalize(language);
        if (!SUPPORTED_LANGUAGES.contains(normalized)) {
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

    public Set<String> supportedLanguages() {
        return Collections.unmodifiableSet(SUPPORTED_LANGUAGES);
    }

    public String message(CommandSender recipient, String key, String fallback, Map<String, String> replacements) {
        String language = recipient instanceof org.bukkit.entity.Player player
                ? this.playerLanguages.getOrDefault(player.getUniqueId(), DEFAULT_LANGUAGE)
                : DEFAULT_LANGUAGE;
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
        return this.bundles.getOrDefault(language, this.bundles.get(DEFAULT_LANGUAGE));
    }

    private String normalize(String language) {
        String normalized = language.replace('-', '_');
        if (!normalized.matches("[A-Za-z]{2}_[A-Za-z]{2}")) {
            return "";
        }
        return normalized.substring(0, 2).toLowerCase(Locale.ROOT)
                + "_" + normalized.substring(3, 5).toUpperCase(Locale.ROOT);
    }
}