package com.skripted.sentinelcore.knockback;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/**
 * Correlates a server-applied knockback with a dedicated client round-trip so
 * {@link KnockbackTracker} only starts measuring movement packets the client
 * sent <em>after</em> it had actually processed the velocity packet.
 *
 * <p>Netty preserves per-connection packet ordering, so a synthetic KeepAlive
 * sent immediately after the knockback is applied is guaranteed to reach the
 * client after it; the client's echoed reply is likewise guaranteed to be
 * queued after any movement input already in flight at echo-time. Matching
 * that echo back to the id we sent is what opens the physics window.</p>
 *
 * <p>This is a soft dependency on ProtocolLib, following the same
 * availability pattern as {@code HotbarPacketUI}: if ProtocolLib isn't
 * installed, {@link #isAvailable()} returns false and the caller
 * (see {@code DetectionListener#onVelocity}) falls back to opening the
 * window immediately instead - still functional, just without the
 * packet-confirmed guarantee against in-flight packets.</p>
 */
public final class KnockbackSyncService extends PacketAdapter {
    private final KnockbackTracker tracker;
    private final ProtocolManager protocolManager;
    private final boolean available;

    /** Sync id -> player, so an echoed KeepAlive can be matched back to the pending knockback that sent it. */
    private final Map<Long, UUID> pendingSyncIds = new ConcurrentHashMap<>();

    public KnockbackSyncService(Plugin plugin, KnockbackTracker tracker) {
        super(plugin, ListenerPriority.MONITOR, PacketType.Play.Client.KEEP_ALIVE);
        this.tracker = tracker;

        ProtocolManager manager;
        boolean ok;
        try {
            Plugin protocolLib = plugin.getServer().getPluginManager().getPlugin("ProtocolLib");
            if (protocolLib != null && protocolLib.isEnabled()) {
                manager = ProtocolLibrary.getProtocolManager();
                manager.addPacketListener(this);
                ok = true;
            } else {
                manager = null;
                ok = false;
            }
        } catch (Throwable t) {
            // ProtocolLib jar not present on the classpath at all.
            manager = null;
            ok = false;
        }
        this.protocolManager = manager;
        this.available = ok;

        if (!this.available) {
            plugin.getLogger().warning("ProtocolLib not found - knockback check will open its physics window "
                    + "immediately instead of waiting for a packet-confirmed sync (less precise under jitter, "
                    + "but still functional).");
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    /** Sends the sync packet. Must be called immediately after the triggering velocity was applied. */
    public void sendSync(Player player) {
        if (!this.available) {
            return;
        }
        try {
            long id = ThreadLocalRandom.current().nextLong();
            this.pendingSyncIds.put(id, player.getUniqueId());
            PacketContainer packet = this.protocolManager.createPacket(PacketType.Play.Server.KEEP_ALIVE);
            packet.getLongs().write(0, id);
            this.protocolManager.sendServerPacket(player, packet);
        } catch (Exception e) {
            getPlugin().getLogger().log(Level.WARNING, "Failed to send knockback sync packet to "
                    + player.getName(), e);
        }
    }

    @Override
    public void onPacketReceiving(PacketEvent event) {
        Long id;
        try {
            id = event.getPacket().getLongs().read(0);
        } catch (Exception e) {
            return;
        }
        if (id == null) {
            return;
        }
        UUID playerId = this.pendingSyncIds.remove(id);
        if (playerId != null) {
            this.tracker.openWindow(playerId, System.currentTimeMillis());
        }
    }

    /** Drops any pending sync ids for this player - used on quit to avoid a slow leak from unanswered echoes. */
    public void removePlayer(UUID playerId) {
        this.pendingSyncIds.values().removeIf(playerId::equals);
    }
}
