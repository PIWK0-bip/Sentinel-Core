package com.skripted.sentinelcore.calibration.ui;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.comphenix.protocol.events.PacketContainer;
import com.skripted.sentinelcore.SentinelCorePlugin;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Renders a purely visual, 1-hour draining "durability bar" on a locked
 * hotbar slot (default slot index 8, the last hotbar slot) without ever
 * touching the player's real inventory.
 *
 * <p>This is implemented as raw {@code SET_SLOT} packets sent directly to
 * the client via ProtocolLib. The server-side inventory is never modified,
 * so there is zero duplication risk: a relog, world change, or plugin
 * restart simply stops the packet stream and the client's next legitimate
 * inventory sync (which Bukkit sends automatically) wipes the fake item.</p>
 *
 * <p>If ProtocolLib is not installed, this degrades gracefully: calibration
 * still runs correctly, it simply has no visual timer. This is checked once
 * at construction via {@link #isAvailable()}.</p>
 */
public final class HotbarPacketUI {

    /** Total duration the durability bar represents. */
    public static final int TOTAL_SECONDS = 3600;

    /** Locked hotbar slot index (0-8) used to display the fake item. Slot 8 = last hotbar slot. */
    private static final int HOTBAR_SLOT = 8;

    /** Client-side "window id" for the player's own inventory. */
    private static final int PLAYER_INVENTORY_WINDOW_ID = 0;

    private final SentinelCorePlugin plugin;
    private final ProtocolManager protocolManager;
    private final boolean available;

    private final Map<UUID, BukkitTask> activeTimers = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> remainingSeconds = new ConcurrentHashMap<>();

    public HotbarPacketUI(SentinelCorePlugin plugin) {
        this.plugin = plugin;

        ProtocolManager manager;
        boolean ok;
        try {
            Plugin protocolLib = plugin.getServer().getPluginManager().getPlugin("ProtocolLib");
            if (protocolLib != null && protocolLib.isEnabled()) {
                manager = ProtocolLibrary.getProtocolManager();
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
            plugin.getLogger().warning("ProtocolLib not found - calibration hotbar durability timer disabled "
                    + "(calibration itself is unaffected).");
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    /**
     * Starts the 1-hour visual countdown for a player. Ticks once per
     * (elapsedSeconds / secondsPerTick) so the durability bar drains
     * mathematically and smoothly over exactly {@link #TOTAL_SECONDS}.
     */
    public void start(Player player) {
        if (!this.available) {
            return;
        }
        UUID id = player.getUniqueId();
        stop(player); // clear any prior timer defensively

        this.remainingSeconds.put(id, TOTAL_SECONDS);
        sendFakeItem(player, TOTAL_SECONDS);

        // Update once per real-time second (20 ticks) - cheap, single packet, async-safe payload build.
        BukkitTask task = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            Integer left = this.remainingSeconds.computeIfPresent(id, (k, v) -> v - 1);
            if (left == null) {
                return;
            }
            if (!player.isOnline()) {
                stop(player);
                return;
            }
            if (left <= 0) {
                sendFakeItem(player, 0);
                stop(player);
                return;
            }
            sendFakeItem(player, left);
        }, 20L, 20L);

        this.activeTimers.put(id, task);
    }

    /** Stops the timer and restores the player's real slot 8 item via a normal inventory sync. */
    public void stop(Player player) {
        UUID id = player.getUniqueId();
        BukkitTask task = this.activeTimers.remove(id);
        if (task != null) {
            task.cancel();
        }
        this.remainingSeconds.remove(id);

        if (this.available && player.isOnline()) {
            // Force a real slot resync so the fake packet item is discarded client-side.
            player.getInventory().setItem(HOTBAR_SLOT, player.getInventory().getItem(HOTBAR_SLOT));
            player.updateInventory();
        }
    }

    /** Builds and sends the fake, damage-scaled item for the given remaining seconds. */
    private void sendFakeItem(Player player, int secondsLeft) {
        try {
            ItemStack fake = new ItemStack(Material.IRON_HOE); // any damageable, hoe reads clearly at small icon size
            ItemMeta meta = fake.getItemMeta();
            if (meta instanceof Damageable damageable) {
                int maxDurability = fake.getType().getMaxDurability();
                double fractionElapsed = 1.0D - (secondsLeft / (double) TOTAL_SECONDS);
                int damage = (int) Math.round(fractionElapsed * maxDurability);
                damageable.setDamage(Math.min(maxDurability, Math.max(0, damage)));
            }
            meta.setDisplayName("§7Calibrating §8(§b" + formatClock(secondsLeft) + "§8)");
            meta.setUnbreakable(false);
            fake.setItemMeta(meta);

            PacketContainer packet = this.protocolManager.createPacket(PacketType.Play.Server.SET_SLOT);
            packet.getIntegers().write(0, PLAYER_INVENTORY_WINDOW_ID);
            packet.getIntegers().write(1, 0); // state id; ProtocolLib back-fills a safe default on most 1.21 builds
            packet.getIntegers().write(2, HOTBAR_SLOT);
            packet.getItemModifier().write(0, fake);

            this.protocolManager.sendServerPacket(player, packet);
        } catch (Exception e) {
            this.plugin.getLogger().log(Level.WARNING, "Failed to send calibration hotbar packet to "
                    + player.getName(), e);
        }
    }

    private String formatClock(int seconds) {
        int m = seconds / 60;
        int s = seconds % 60;
        return String.format("%02d:%02d", m, s);
    }
}
