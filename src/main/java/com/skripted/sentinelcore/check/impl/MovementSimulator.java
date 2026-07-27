package com.skripted.sentinelcore.check.impl;

import com.cryptomorin.xseries.XEnchantment;
import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.profile.PlayerProfile;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Predicts the maximum plausible horizontal travel distance a player can achieve
 * in one tick from server-authoritative player state, effects, terrain, and
 * recently applied server velocity.
 *
 * <p>Velocity is only admitted from {@code PlayerVelocityEvent} within a
 * bounded window. Reading the player's current velocity alone would make the
 * movement envelope permanently permissive during ordinary locomotion.
 */
public final class MovementSimulator {
    private static final double DEFAULT_WALK_SPEED_ATTRIBUTE = 0.2D;
    private static final double BASE_WALK_SPEED = 0.1D;
    private static final double SPRINT_MULTIPLIER = 1.3D;
    private static final double AIR_MULTIPLIER = 0.6D;
    private static final double WATER_MULTIPLIER = 0.8D;
    private static final double LAVA_MULTIPLIER = 0.5D;
    private static final double ICE_BOOST = 1.4D;
    // Sprint-jumping repeatedly on ice ("ice bhop") lets vanilla momentum accumulate well
    // beyond the steady-state ICE_BOOST figure, because the reduced friction never fully
    // decelerates the player between hops. Applied only while airborne and only for a short
    // window after the player was actually grounded on ice - see PlayerProfile#markIceContact.
    private static final double ICE_BUNNY_HOP_MULTIPLIER = 2.2D;
    private static final long ICE_CONTACT_RECENCY_MILLIS = 400L;
    // Vanilla applies a one-time forward burst the instant a sprinting player leaves the
    // ground on a jump ("sprint-jump lunge") - independent of and in addition to Jump
    // Boost. It isn't a steady-state speed multiplier, so it doesn't belong in the
    // sprint/air multipliers above; it only applies for a short window right at takeoff.
    private static final double SPRINT_JUMP_LUNGE_BOOST = 0.15D;
    private static final long SPRINT_JUMP_RECENCY_MILLIS = 100L;
    private static final double SOUL_SAND_FACTOR = 0.4D;
    private static final double HONEY_SLOW = 0.5D;
    private static final double SPEED_PER_LEVEL = 0.2D;
    private static final double SLOWNESS_PER_LEVEL = 0.15D;
    private static final double JUMP_BOOST_HORIZONTAL = 0.1D;
    private static final double LEVITATION_Y_PER_LEVEL = 0.16D;
    private static final double DOLPHIN_GRACE_BOOST = 1.3D;
    private static final double DEPTH_STRIDER_PER_LEVEL = 0.333D;
    private static final double SOUL_SPEED_BOOST = 1.3D;
    private static final double ELYTRA_BASE_SPEED = 0.6D;
    private static final double ELYTRA_SPRINT_MULTIPLIER = 1.2D;
    private static final double VEHICLE_BASE_SPEED = 0.4D;
    private static final double BOAT_ICE_MULTIPLIER = 3.5D;
    private static final double FLY_SPEED_TO_BLOCKS_PER_TICK = 5.0D;
    private static final double MINIMUM_PREDICTED = 0.01D;
    private static final double MAX_VEHICLE_SPEED = 8.0D;

    private MovementSimulator() {
    }

    /**
     * Computes the maximum horizontal distance, in blocks, the player can
     * plausibly travel in one tick.
     *
     * @param player current server-side player state
     * @param profile player state containing server-issued velocity history
     * @param config live movement configuration
     * @param now current monotonic observation time in milliseconds
     * @return predicted maximum horizontal travel for one tick
     */
    public static double predictMaxHorizontal(Player player, PlayerProfile profile, ConfigManager config, long now) {
        double safetyMargin = config.movementSafetyMargin();
        if (player.isFlying()) {
            return Math.max(MINIMUM_PREDICTED, player.getFlySpeed() * FLY_SPEED_TO_BLOCKS_PER_TICK * safetyMargin);
        }

        Location location = player.getLocation();
        Block currentBlock = location.getBlock();
        Material currentType = currentBlock.getType();
        Material aboveType = currentBlock.getRelative(BlockFace.UP).getType();
        Material belowType = currentBlock.getRelative(BlockFace.DOWN).getType();
        double speed = BASE_WALK_SPEED * (player.getWalkSpeed() / DEFAULT_WALK_SPEED_ATTRIBUTE);

        if (player.isSprinting()) {
            speed *= SPRINT_MULTIPLIER;
        }

        double speedAmplifier = getAmplifier(player, PotionEffectType.SPEED);
        double slownessAmplifier = getAmplifier(player, PotionEffectType.SLOWNESS);
        if (speedAmplifier > 0.0D) {
            speed *= 1.0D + speedAmplifier * SPEED_PER_LEVEL;
        }
        if (slownessAmplifier > 0.0D) {
            speed *= Math.max(0.0D, 1.0D - slownessAmplifier * SLOWNESS_PER_LEVEL);
        }

        if (player.isInsideVehicle()) {
            speed = Math.max(speed, VEHICLE_BASE_SPEED);
            if (player.getVehicle() instanceof org.bukkit.entity.Boat) {
                if (isIce(belowType) || isIce(currentBlock.getRelative(BlockFace.DOWN, 2).getType())) {
                    speed = Math.max(speed, BOAT_ICE_MULTIPLIER);
                }
                speed = Math.max(speed, 0.35D);
            } else if (player.getVehicle() instanceof org.bukkit.entity.Minecart) {
                speed = Math.max(speed, 0.6D);
            }
            return Math.max(MINIMUM_PREDICTED, Math.min(MAX_VEHICLE_SPEED, speed * config.movementVehicleSafetyMultiplier()));
        }

        if (player.isGliding()) {
            speed = ELYTRA_BASE_SPEED * (player.isSprinting() ? ELYTRA_SPRINT_MULTIPLIER : 1.0D);
            if (player.isRiptiding()) {
                speed = 2.0D;
            }
            if (player.hasPotionEffect(PotionEffectType.LEVITATION)) {
                speed = Math.max(speed, 1.2D);
            }
            speed = Math.max(speed, config.movementElytraFireworkSpeed());
            return Math.max(MINIMUM_PREDICTED, speed * config.movementElytraSafetyMultiplier());
        }

        boolean inLava = player.isInLava();
        boolean inWater = player.isInWater()
                || currentType == Material.BUBBLE_COLUMN
                || player.isRiptiding() && player.isInWaterOrRainOrBubbleColumn();

        if (inLava) {
            speed *= LAVA_MULTIPLIER;
            return Math.max(MINIMUM_PREDICTED, speed * safetyMargin);
        }

        if (inWater) {
            if (player.isRiptiding()) {
                return config.movementRiptideMaximumSpeed();
            }

            speed *= WATER_MULTIPLIER;
            if (player.isSwimming()) {
                speed *= SPRINT_MULTIPLIER;
            }
            double depthStrider = getEnchantLevel(player, "DEPTH_STRIDER");
            if (depthStrider > 0.0D) {
                speed *= 1.0D + DEPTH_STRIDER_PER_LEVEL * depthStrider;
            }
            if (hasPotion(player, PotionEffectType.DOLPHINS_GRACE)) {
                speed *= DOLPHIN_GRACE_BOOST;
            }
            if (currentType == Material.BUBBLE_COLUMN) {
                speed *= 1.2D;
            }
            return Math.max(MINIMUM_PREDICTED, speed * safetyMargin);
        }

        boolean groundedOnIce = player.isOnGround() && isIce(belowType);
        if (groundedOnIce) {
            speed *= ICE_BOOST;
            profile.markIceContact(now);
        }
        if (belowType == Material.SOUL_SAND) {
            speed *= SOUL_SAND_FACTOR;
            if (getEnchantLevel(player, "SOUL_SPEED") > 0) {
                speed *= SOUL_SPEED_BOOST;
            }
        }
        if (belowType == Material.HONEY_BLOCK) {
            speed *= HONEY_SLOW;
        }
        if (currentType == Material.COBWEB || currentType == Material.POWDER_SNOW) {
            speed *= 0.3D;
        }
        if (isClimbable(currentType) || isClimbable(aboveType)) {
            speed *= 0.35D;
        }
        if (belowType == Material.MUD) {
            speed *= 0.65D;
        }

        if (!player.isOnGround()) {
            speed *= AIR_MULTIPLIER;
            double jumpBoost = getRawAmplifier(player, PotionEffectType.JUMP_BOOST);
            if (jumpBoost > 0.0D) {
                speed += jumpBoost * JUMP_BOOST_HORIZONTAL;
            }
            if (player.isSprinting() && profile.hasRecentIceContact(now, ICE_CONTACT_RECENCY_MILLIS)) {
                speed *= ICE_BUNNY_HOP_MULTIPLIER;
            }
            if (player.isSprinting() && profile.hasRecentSprintJump(now, SPRINT_JUMP_RECENCY_MILLIS)) {
                speed += SPRINT_JUMP_LUNGE_BOOST;
            }
        }

        double recentVelocity = profile.recentHorizontalVelocity(now, config.movementVelocityWindowMillis());
        if (recentVelocity >= config.movementVelocityMinimum()) {
            speed = Math.max(speed, (speed + recentVelocity * config.movementVelocityBoostFactor())
                    * config.movementVelocityBoostMultiplier());
        }

        double levitation = getRawAmplifier(player, PotionEffectType.LEVITATION);
        if (levitation > 0.0D) {
            speed += levitation * LEVITATION_Y_PER_LEVEL * 0.4D;
        }
        if (hasPotion(player, PotionEffectType.SLOW_FALLING)) {
            speed = Math.max(speed, 0.25D);
        }

        return Math.max(MINIMUM_PREDICTED, speed * safetyMargin);
    }

    private static double getAmplifier(Player player, PotionEffectType type) {
        PotionEffect effect = player.getPotionEffect(type);
        return effect == null ? 0.0D : effect.getAmplifier() + 1.0D;
    }

    private static double getRawAmplifier(Player player, PotionEffectType type) {
        PotionEffect effect = player.getPotionEffect(type);
        return effect == null ? 0.0D : effect.getAmplifier();
    }

    private static boolean hasPotion(Player player, PotionEffectType type) {
        return player.hasPotionEffect(type);
    }

    private static boolean isIce(Material material) {
        return material == Material.ICE || material == Material.PACKED_ICE
                || material == Material.BLUE_ICE || material == Material.FROSTED_ICE;
    }

    private static int getEnchantLevel(Player player, String enchantmentName) {
        ItemStack boots = player.getInventory().getBoots();
        if (boots == null || !boots.hasItemMeta()) {
            return 0;
        }
        return XEnchantment.matchXEnchantment(enchantmentName)
                .map(enchantment -> boots.getEnchantmentLevel(enchantment.getEnchant()))
                .orElse(0);
    }

    private static boolean isClimbable(Material material) {
        return material == Material.LADDER || material == Material.VINE
                || material == Material.SCAFFOLDING || material == Material.TWISTING_VINES
                || material == Material.TWISTING_VINES_PLANT || material == Material.WEEPING_VINES
                || material == Material.WEEPING_VINES_PLANT || material == Material.CAVE_VINES
                || material == Material.CAVE_VINES_PLANT;
    }

    /**
     * True when the player currently occupies (or has their head inside) a block
     * vanilla treats as climbable, e.g. a ladder or vine. Shared with checks that
     * need to grant extra movement tolerance during climbing, since vanilla
     * ladder/scaffolding momentum (lateral "pop off" hops, quick direction
     * reversals near the top of a climb) is easy to mistake for horizontal
     * cheats if only the steady-state speed multiplier is considered.
     */
    public static boolean isClimbing(Player player) {
        Location location = player.getLocation();
        Block currentBlock = location.getBlock();
        return isClimbable(currentBlock.getType())
                || isClimbable(currentBlock.getRelative(BlockFace.UP).getType());
    }

    /**
     * True when the player is in water, a bubble column, or otherwise subject to
     * liquid physics. Shared with checks that need extra tolerance for the buffety,
     * current-driven movement liquids produce (e.g. bubble column ejection, wave
     * bobbing, riptide/depth-strider bursts) that a pure steady-state speed model
     * under-predicts on any single tick.
     */
    public static boolean isInLiquid(Player player) {
        Material currentType = player.getLocation().getBlock().getType();
        return player.isInWater() || player.isInLava() || currentType == Material.BUBBLE_COLUMN
                || (player.isRiptiding() && player.isInWaterOrRainOrBubbleColumn());
    }
}