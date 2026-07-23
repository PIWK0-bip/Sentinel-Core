package com.skripted.sentinelcore.compat;

import org.bukkit.Bukkit;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VersionCompatibility {
    private static final Pattern MINECRAFT_VERSION = Pattern.compile("\\(MC: (\\d+)\\.(\\d+)(?:\\.\\d+)?\\)");
    private static final int SUPPORTED_MAJOR = 1;
    private static final int SUPPORTED_MINOR = 21;

    private VersionCompatibility() {
    }

    public static boolean isSupported() {
        Matcher matcher = MINECRAFT_VERSION.matcher(Bukkit.getVersion());
        if (!matcher.find()) {
            return false;
        }

        return Integer.parseInt(matcher.group(1)) == SUPPORTED_MAJOR
                && Integer.parseInt(matcher.group(2)) == SUPPORTED_MINOR;
    }

    public static String supportedMessage() {
        return "Validated Paper compatibility group: Minecraft 1.21.x on Java "
                + Runtime.version().feature() + ".";
    }

    public static String unsupportedMessage() {
        return "Unsupported server version '" + Bukkit.getVersion()
                + "'. This SentinelCore artifact is built for Minecraft 1.21.x on Java 21. "
                + "Do not run it on 1.16–1.20; those compatibility artifacts require their "
                + "own completed API adapters and are not published by this build.";
    }
}