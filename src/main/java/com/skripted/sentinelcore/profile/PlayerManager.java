package com.skripted.sentinelcore.profile;

import org.bukkit.Bukkit;

/**
 * Reads lightweight player and server timing information needed by detectors.
 */
public final class PlayerManager {
    private PlayerManager() {
    }

    public static double currentTps() {
        double[] tps = Bukkit.getServer().getTPS();
        return tps.length == 0 ? 20.0D : Math.min(20.0D, tps[0]);
    }
}