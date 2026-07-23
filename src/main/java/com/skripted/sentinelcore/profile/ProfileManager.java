package com.skripted.sentinelcore.profile;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns the lifetime of in-memory adaptive profiles for online players.
 */
public final class ProfileManager {
    private final Map<UUID, PlayerProfile> profiles = new ConcurrentHashMap<>();

    public PlayerProfile getOrCreate(UUID uniqueId) {
        return this.profiles.computeIfAbsent(uniqueId, PlayerProfile::new);
    }

    public PlayerProfile get(UUID uniqueId) {
        return this.profiles.get(uniqueId);
    }

    public void remove(UUID uniqueId) {
        this.profiles.remove(uniqueId);
    }

    public void retainPlayers(Set<UUID> onlinePlayerIds) {
        this.profiles.keySet().removeIf(uniqueId -> !onlinePlayerIds.contains(uniqueId));
    }

    public void clear() {
        this.profiles.clear();
    }
}