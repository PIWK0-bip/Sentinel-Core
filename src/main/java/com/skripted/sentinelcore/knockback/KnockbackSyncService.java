package com.skripted.sentinelcore.knockback;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPong;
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
 * <p>Netty preserves per-connection packet ordering, so a synthetic
 * {@code Ping} sent immediately after the knockback is applied is guaranteed
 * to reach the client after it; the client's echoed {@code Pong} is likewise
 * guaranteed to be queued after any movement input already in flight at
 * echo-time. Matching that echo back to the id we sent is what opens the
 * physics window.</p>
 *
 * <p>This is a soft dependency on PacketEvents, following the same
 * availability pattern as {@code HotbarPacketUI}: if PacketEvents isn't
 * installed/initialized, {@link #isAvailable()} returns false and the caller
 * (see {@code DetectionListener#onVelocity}) falls back to opening the
 * window immediately instead - still functional, just without the
 * packet-confirmed guarantee against in-flight packets.</p>
 */
public final class KnockbackSyncService extends PacketListenerAbstract {
    private final Plugin plugin;
    private final KnockbackTracker tracker;
    private final boolean available;

    /** Sync id -> player, so an echoed Pong can be matched back to the pending knockback that sent it. */
    private final Map<Integer, UUID> pendingSyncIds = new ConcurrentHashMap<>();

    public KnockbackSyncService(Plugin plugin, KnockbackTracker tracker) {
        super(PacketListenerPriority.MONITOR);
        this.plugin = plugin;
        this.tracker = tracker;

        boolean ok;
        try {
            ok = PacketEvents.getAPI() != null && PacketEvents.getAPI().isInitialized();
            if (ok) {
                PacketEvents.getAPI().getEventManager().registerListener(this);
            }
        } catch (Throwable t) {
            // PacketEvents jar not present on the classpath at all, or not yet initialized.
            ok = false;
        }
        this.available = ok;

        if (!this.available) {
            plugin.getLogger().warning("PacketEvents not found - knockback check will open its physics window "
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
            int id = ThreadLocalRandom.current().nextInt();
            this.pendingSyncIds.put(id, player.getUniqueId());
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            PacketEvents.getAPI().getPlayerManager().sendPacket(user, new WrapperPlayServerPing(id));
        } catch (Exception e) {
            this.plugin.getLogger().log(Level.WARNING, "Failed to send knockback sync packet to "
                    + player.getName(), e);
        }
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getPacketType() != PacketType.Play.Client.PONG) {
            return;
        }
        int id;
        try {
            id = new WrapperPlayClientPong(event).getId();
        } catch (Exception e) {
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
