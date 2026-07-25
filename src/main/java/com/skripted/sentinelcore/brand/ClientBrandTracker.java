package com.skripted.sentinelcore.brand;

import com.skripted.sentinelcore.SentinelCorePlugin;
import com.skripted.sentinelcore.profile.PlayerProfile;
import com.skripted.sentinelcore.profile.ProfileManager;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Captures the client brand string (vanilla/Fabric/Forge/Lunar/Badlion/etc.) reported by each
 * player and cross-checks it against the plugin channels the client actually has registered.
 *
 * <p>Detection sources, in priority order:
 * <ol>
 *     <li>{@code Player#getClientBrandName()} when the running Paper build exposes it.</li>
 *     <li>The {@code minecraft:brand} plugin channel (modern clients).</li>
 *     <li>The legacy {@code MC|Brand} plugin channel (pre-1.13 backwards compatibility).</li>
 * </ol>
 *
 * <p>Spoofing analysis: a client that reports a "clean" brand (vanilla) while having
 * Forge/Fabric/Quilt handshake channels - or channels known to belong to popular cheat/utility
 * clients - open at the protocol level is flagged via {@link PlayerProfile#setBrandSpoofWarning}.
 */
public final class ClientBrandTracker implements Listener, PluginMessageListener {

    private static final String MODERN_CHANNEL = "minecraft:brand";
    private static final String LEGACY_CHANNEL = "MC|Brand";

    /** Channel name prefixes/substrings that only mod-loaded clients (Forge/Fabric/Quilt) register. */
    private static final List<String> MOD_LOADER_CHANNEL_MARKERS = List.of(
            "fml:", "fml|", "forge:", "fabric:", "quilt:", "fabric-screen-handler-api"
    );

    /** Channel name substrings associated with known cheat/utility mods. Extend as needed. */
    private static final List<String> SUSPICIOUS_CHANNEL_MARKERS = List.of(
            "wurst", "impact", "future-client", "sigma", "meteor-client", "wolfram-client", "aristois"
    );

    private static final Set<String> KNOWN_VANILLA_BRANDS = Set.of("vanilla");
    private static final Set<String> KNOWN_MOD_LOADER_BRANDS = Set.of("fabric", "forge", "quilt", "neoforge");
    private static final Set<String> KNOWN_PERFORMANCE_CLIENT_BRANDS = Set.of(
            "lunar", "lunarclient", "badlion", "labymod", "feather"
    );

    private final SentinelCorePlugin plugin;
    private final ProfileManager profileManager;

    public ClientBrandTracker(SentinelCorePlugin plugin, ProfileManager profileManager) {
        this.plugin = plugin;
        this.profileManager = profileManager;
    }

    /** Registers the plugin message channels and the join listener. Call once from onEnable. */
    public void register() {
        Messenger messenger = Bukkit.getMessenger();
        if (!messenger.isIncomingChannelRegistered(this.plugin, MODERN_CHANNEL)) {
            messenger.registerIncomingPluginChannel(this.plugin, MODERN_CHANNEL, this);
        }
        registerLegacyChannelIfSupported(messenger);
        Bukkit.getPluginManager().registerEvents(this, this.plugin);
    }

    public void unregister() {
        Messenger messenger = Bukkit.getMessenger();
        messenger.unregisterIncomingPluginChannel(this.plugin, MODERN_CHANNEL, this);
        unregisterLegacyChannelIfSupported(messenger);
    }

    /**
     * Modern Paper/Bukkit builds (1.13+) enforce a {@code namespace:path} format on plugin
     * channels and reject the legacy {@code MC|Brand} string outright with an
     * {@link IllegalArgumentException}. That channel is only ever sent by pre-1.13 clients
     * anyway, so on modern server builds this is simply a no-op; older Bukkit/Spigot cores
     * that still accept it will register it normally.
     */
    private void registerLegacyChannelIfSupported(Messenger messenger) {
        try {
            if (!messenger.isIncomingChannelRegistered(this.plugin, LEGACY_CHANNEL)) {
                messenger.registerIncomingPluginChannel(this.plugin, LEGACY_CHANNEL, this);
            }
        } catch (IllegalArgumentException rejectedByModernMessenger) {
            this.plugin.getLogger().fine("Skipping legacy MC|Brand channel registration: "
                    + rejectedByModernMessenger.getMessage());
        }
    }

    private void unregisterLegacyChannelIfSupported(Messenger messenger) {
        try {
            messenger.unregisterIncomingPluginChannel(this.plugin, LEGACY_CHANNEL, this);
        } catch (IllegalArgumentException rejectedByModernMessenger) {
            // Never registered on this server build; nothing to clean up.
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        // Give the client a moment to finish sending its brand + channel registration payloads
        // before the first evaluation; both arrive during/just after configuration/login.
        Bukkit.getScheduler().runTaskLater(this.plugin, () -> capture(player), 20L);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!channel.equals(MODERN_CHANNEL) && !channel.equals(LEGACY_CHANNEL)) {
            return;
        }
        String brand = decodeBrandString(message);
        if (brand == null) {
            return;
        }
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());
        profile.setClientBrand(sanitize(brand));
        evaluateSpoofing(player, profile);
    }

    private void capture(Player player) {
        if (!player.isOnline()) {
            return;
        }
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());

        String paperBrand = tryPaperBrand(player);
        if (paperBrand != null && !paperBrand.isBlank()) {
            profile.setClientBrand(sanitize(paperBrand));
        }

        evaluateSpoofing(player, profile);
    }

    /**
     * Uses the Paper API's {@code getClientBrandName()} when available. Reflection-free direct
     * call is used because SentinelCore already targets modern Paper; wrapped defensively in
     * case of running on a Bukkit/Spigot fork or an older Paper build without the method.
     */
    private String tryPaperBrand(Player player) {
        try {
            return player.getClientBrandName();
        } catch (Throwable unsupported) {
            return null;
        }
    }

    private void evaluateSpoofing(Player player, PlayerProfile profile) {
        Set<String> channels = player.getListeningPluginChannels();
        profile.updateObservedPluginChannels(channels);
        if (channels == null || channels.isEmpty()) {
            return;
        }

        String brand = profile.getClientBrand();
        boolean claimsVanilla = brand == null || KNOWN_VANILLA_BRANDS.contains(brand.toLowerCase(Locale.ROOT));
        if (!claimsVanilla) {
            // A player that openly reports Fabric/Forge/Lunar/etc. isn't "spoofing" anything;
            // mismatched channels are expected for those brands.
            return;
        }

        boolean hasModLoaderChannel = channels.stream().anyMatch(this::isModLoaderChannel);
        boolean hasSuspiciousChannel = channels.stream().anyMatch(this::isSuspiciousChannel);

        if (hasModLoaderChannel || hasSuspiciousChannel) {
            if (!profile.isBrandSpoofWarning()) {
                profile.setBrandSpoofWarning(true);
                this.plugin.getLogger().warning("[ClientBrand] " + player.getName()
                        + " reports brand '" + brand + "' but has non-vanilla plugin channels open: "
                        + channels);
            }
        } else {
            profile.setBrandSpoofWarning(false);
        }
    }

    private boolean isModLoaderChannel(String channel) {
        String lower = channel.toLowerCase(Locale.ROOT);
        return MOD_LOADER_CHANNEL_MARKERS.stream().anyMatch(lower::contains);
    }

    private boolean isSuspiciousChannel(String channel) {
        String lower = channel.toLowerCase(Locale.ROOT);
        return SUSPICIOUS_CHANNEL_MARKERS.stream().anyMatch(lower::contains);
    }

    private String sanitize(String brand) {
        String stripped = ChatColor.stripColor(brand);
        String trimmed = stripped == null ? "" : stripped.trim();
        return trimmed.isEmpty() ? "unknown" : trimmed;
    }

    /**
     * Decodes a Minecraft-protocol string (VarInt length prefix + UTF-8 bytes) as sent on both
     * the modern and legacy brand channels. Not the same encoding as {@link java.io.DataInputStream#readUTF()}.
     */
    private String decodeBrandString(byte[] message) {
        if (message == null || message.length == 0) {
            return null;
        }
        try {
            int[] cursor = {0};
            int length = readVarInt(message, cursor);
            if (length < 0 || length > message.length - cursor[0]) {
                return null;
            }
            return new String(message, cursor[0], length, StandardCharsets.UTF_8);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private int readVarInt(byte[] data, int[] cursor) {
        int numRead = 0;
        int result = 0;
        byte read;
        do {
            if (cursor[0] >= data.length) {
                throw new IllegalStateException("VarInt truncated");
            }
            read = data[cursor[0]++];
            result |= (read & 0b01111111) << (7 * numRead);
            numRead++;
            if (numRead > 5) {
                throw new IllegalStateException("VarInt too big");
            }
        } while ((read & 0b10000000) != 0);
        return result;
    }

    /**
     * Formats a profile's client brand for admin-facing output (commands, logs), colour-coding
     * known-vanilla, known mod-loader, known third-party performance clients, and unrecognized
     * strings differently, and appending a warning tag when spoofing was detected.
     */
    public static String formatForAdmin(PlayerProfile profile) {
        String brand = profile.getClientBrand();
        String base;
        if (brand == null || brand.isBlank()) {
            base = "§7unknown";
        } else {
            String lower = brand.toLowerCase(Locale.ROOT);
            if (KNOWN_VANILLA_BRANDS.contains(lower)) {
                base = "§avanilla";
            } else if (KNOWN_PERFORMANCE_CLIENT_BRANDS.contains(lower)) {
                base = "§b" + brand;
            } else if (KNOWN_MOD_LOADER_BRANDS.contains(lower)) {
                base = "§e" + brand;
            } else {
                base = "§c" + brand + " §7(unrecognized)";
            }
        }
        if (profile.isBrandSpoofWarning()) {
            base += " §c§lSPOOF?";
        }
        return base;
    }
}