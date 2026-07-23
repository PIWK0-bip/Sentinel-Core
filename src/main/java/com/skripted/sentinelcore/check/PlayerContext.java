package com.skripted.sentinelcore.check;

import com.skripted.sentinelcore.profile.PlayerProfile;
import org.bukkit.entity.Player;

/**
 * Supplies a check with the player, current adaptive profile, and server health context.
 */
public record PlayerContext(Player player, PlayerProfile profile, double tps, boolean exempt) {
}