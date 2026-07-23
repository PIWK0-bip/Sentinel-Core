package com.skripted.sentinelcore.check;

import org.bukkit.entity.Player;

import java.util.Set;
import java.util.UUID;

/**
 * Defines the complete lifecycle and evidence contract of an isolated detection module.
 */
public interface AntiCheatCheck {
    String id();

    void enable();

    void disable();

    CheckOutcome handle(PlayerContext context, CheckSample sample);

    void reward(Player player);

    void punish(Player player, CheckOutcome outcome);

    double violations(Player player);

    void decay(Player player);

    void removePlayer(UUID playerId);

    default void reload() {
    }

    default void retainPlayers(Set<UUID> onlinePlayerIds) {
    }

    default CheckStage stage() {
        return CheckStage.MODERATE;
    }
}