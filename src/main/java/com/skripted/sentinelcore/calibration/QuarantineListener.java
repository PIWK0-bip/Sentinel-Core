package com.skripted.sentinelcore.calibration;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;

import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Hooks the events that a calibration subject must not be able to trigger
 * while inside the isolated void world: gamemode changes, item drops, and
 * any command outside a small explicit whitelist. Any violation invokes the
 * supplied teardown callback, which {@code ActiveCalibrationManager} wires
 * to an immediate asynchronous session teardown.
 *
 * <p>Movement itself is deliberately NOT blocked here beyond the explicit
 * freeze window (that's a short, state-machine-driven hard freeze handled
 * by {@code ActiveCalibrationManager} directly) - free movement during the
 * active phase is exactly what the {@code HeuristicEngine} needs to sample.</p>
 */
public final class QuarantineListener implements Listener {

    private static final Set<String> COMMAND_WHITELIST = Set.of("/ac", "/sentinelcore", "/msg", "/tell", "/r");

    private final CalibrationMembership membership;
    private final BiConsumer<UUID, String> onViolation;

    /**
     * @param membership   supplies the set of currently-quarantined player ids
     * @param onViolation  invoked with (playerId, reason) on any quarantine breach
     */
    public QuarantineListener(CalibrationMembership membership, BiConsumer<UUID, String> onViolation) {
        this.membership = membership;
        this.onViolation = onViolation;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (isQuarantined(event.getPlayer())) {
            event.setCancelled(true);
            violate(event.getPlayer(), "attempted gamemode change to " + event.getNewGameMode());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDropItem(PlayerDropItemEvent event) {
        if (isQuarantined(event.getPlayer())) {
            event.setCancelled(true);
            violate(event.getPlayer(), "attempted to drop an item");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFlightToggle(PlayerToggleFlightEvent event) {
        if (isQuarantined(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!isQuarantined(event.getPlayer())) {
            return;
        }
        String command = event.getMessage().toLowerCase(java.util.Locale.ROOT);
        boolean whitelisted = COMMAND_WHITELIST.stream().anyMatch(command::startsWith);
        if (!whitelisted) {
            event.setCancelled(true);
            violate(event.getPlayer(), "attempted non-whitelisted command: " + event.getMessage());
        }
    }

    /** Prevents the calibration subject from taking or dealing damage while quarantined - not part of the sample set. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && isQuarantined(player)
                && !(event instanceof EntityDamageByEntityEvent)) {
            event.setCancelled(true);
        }
    }

    private boolean isQuarantined(Player player) {
        return this.membership.isQuarantined(player.getUniqueId());
    }

    private void violate(Player player, String reason) {
        this.onViolation.accept(player.getUniqueId(), reason);
    }

    /** Minimal indirection so this listener doesn't depend on ActiveCalibrationManager directly. */
    public interface CalibrationMembership {
        boolean isQuarantined(UUID playerId);
    }
}
