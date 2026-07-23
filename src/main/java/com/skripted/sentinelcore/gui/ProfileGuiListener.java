package com.skripted.sentinelcore.gui;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;

/**
 * Protects SentinelCore dashboards from inventory interaction and releases closed views.
 */
public final class ProfileGuiListener implements Listener {
    private final ProfileGui profileGui;

    public ProfileGuiListener(ProfileGui profileGui) {
        this.profileGui = profileGui;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (this.profileGui.isManaged(event.getInventory())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        this.profileGui.close(event.getInventory());
    }
}