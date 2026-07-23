package com.skripted.sentinelcore.gui;

import com.cryptomorin.xseries.XMaterial;
import com.skripted.sentinelcore.profile.PlayerProfile;
import com.skripted.sentinelcore.profile.ProfileManager;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Renders a read-only inventory dashboard for a player's live adaptive profile.
 */
public final class ProfileGui {
    private final ProfileManager profileManager;
    private final Map<Inventory, UUID> openProfiles = new HashMap<>();

    public ProfileGui(ProfileManager profileManager) {
        this.profileManager = profileManager;
    }

    /**
     * Opens a concise live statistics dashboard for the requested profile.
     *
     * @param viewer staff member opening the dashboard
     * @param target player whose profile is displayed
     */
    public void open(Player viewer, Player target) {
        PlayerProfile profile = this.profileManager.getOrCreate(target.getUniqueId());
        Inventory inventory = Bukkit.createInventory(null, 27, "§bSentinel §8| §f" + target.getName());

        inventory.setItem(11, item("COMPASS", "§bMovement Profile", List.of(
                "§7Skill score: §f" + format(profile.skillScore()),
                "§7Average ratio: §f" + format(profile.getMovementRatios().average()),
                "§7Samples: §f" + profile.getMovementRatios().size()
        )));
        inventory.setItem(13, item("CLOCK", "§bClick Profile", List.of(
                "§7Reaction score: §f" + format(profile.reactionScore()),
                "§7Average interval: §f" + format(profile.getClickIntervals().average()) + "ms",
                "§7Deviation: §f" + format(profile.getClickIntervals().standardDeviation()) + "ms"
        )));
        inventory.setItem(15, item("TARGET", "§bCombat Profile", List.of(
                "§7Average reach: §f" + format(profile.getReachDistances().average()),
                "§7Reach deviation: §f" + format(profile.getReachDistances().standardDeviation()),
                "§7Ping: §f" + target.getPing() + "ms"
        )));
        inventory.setItem(22, item("PAPER", "§bProfile State", List.of(
                "§7Exempt: §f" + profile.isExempt(),
                "§7Debug: §f" + profile.isDebugEnabled(),
                "§7Bypass: §f" + profile.isBypass()
        )));

        this.openProfiles.put(inventory, target.getUniqueId());
        viewer.openInventory(inventory);
    }

    public boolean isManaged(Inventory inventory) {
        return this.openProfiles.containsKey(inventory);
    }

    public void close(Inventory inventory) {
        this.openProfiles.remove(inventory);
    }

    public void clear() {
        this.openProfiles.clear();
    }

    private ItemStack item(String materialName, String name, List<String> lore) {
        ItemStack item = XMaterial.matchXMaterial(materialName)
                .map(XMaterial::parseItem)
                .filter(java.util.Objects::nonNull)
                .orElseGet(() -> XMaterial.matchXMaterial("STONE")
                        .map(XMaterial::parseItem)
                        .filter(java.util.Objects::nonNull)
                        .orElseThrow(() -> new IllegalStateException("XSeries could not resolve a universal fallback material")));

        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }

        meta.setDisplayName(ChatColor.translateAlternateColorCodes('&', name));
        List<String> coloredLore = new ArrayList<>();
        for (String line : lore) {
            coloredLore.add(ChatColor.translateAlternateColorCodes('&', line));
        }
        meta.setLore(coloredLore);
        item.setItemMeta(meta);
        return item;
    }

    private String format(double value) {
        return String.format("%.2f", value);
    }
}