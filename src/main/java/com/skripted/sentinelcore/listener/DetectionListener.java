package com.skripted.sentinelcore.listener;

import com.skripted.sentinelcore.calibration.ActiveCalibrationManager;
import com.skripted.sentinelcore.check.CheckRegistry;
import com.skripted.sentinelcore.check.impl.ClickSample;
import com.skripted.sentinelcore.check.impl.FallImpactSample;
import com.skripted.sentinelcore.check.impl.KnockbackSample;
import com.skripted.sentinelcore.check.impl.MovementSample;
import com.skripted.sentinelcore.check.impl.MovementSimulator;
import com.skripted.sentinelcore.check.impl.ReachSample;
import com.skripted.sentinelcore.check.impl.RotationSample;
import com.skripted.sentinelcore.check.impl.SurfaceMovementSample;
import com.skripted.sentinelcore.check.impl.TimerSample;
import com.skripted.sentinelcore.check.impl.VerticalMotionSample;
import com.skripted.sentinelcore.config.ConfigManager;
import com.skripted.sentinelcore.knockback.KnockbackSyncService;
import com.skripted.sentinelcore.knockback.KnockbackTracker;
import com.skripted.sentinelcore.profile.PlayerProfile;
import com.skripted.sentinelcore.profile.ProfileManager;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * Converts Bukkit events into compact observations for isolated anti-cheat checks.
 * Also feeds movement data into the active calibration system when applicable.
 */
public final class DetectionListener implements Listener {
    private final CheckRegistry checkRegistry;
    private final ProfileManager profileManager;
    private final ConfigManager configManager;
    private final ActiveCalibrationManager calibrationManager;
    private final KnockbackTracker knockbackTracker;
    private final KnockbackSyncService knockbackSyncService;

    public DetectionListener(CheckRegistry checkRegistry, ProfileManager profileManager,
                             ConfigManager configManager, ActiveCalibrationManager calibrationManager) {
        this(checkRegistry, profileManager, configManager, calibrationManager, null, null);
    }

    public DetectionListener(CheckRegistry checkRegistry, ProfileManager profileManager,
                             ConfigManager configManager, ActiveCalibrationManager calibrationManager,
                             KnockbackTracker knockbackTracker, KnockbackSyncService knockbackSyncService) {
        this.checkRegistry = checkRegistry;
        this.profileManager = profileManager;
        this.configManager = configManager;
        this.calibrationManager = calibrationManager;
        this.knockbackTracker = knockbackTracker;
        this.knockbackSyncService = knockbackSyncService;
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getFrom() == null || event.getTo() == null || !event.getFrom().getWorld().equals(event.getTo().getWorld())) {
            return;
        }

        Player player = event.getPlayer();
        Location from = event.getFrom();
        Location to = event.getTo();
        long now = System.currentTimeMillis();

        // ---- calibration feed ----
        boolean wasOnGround = from.getBlock().getRelative(org.bukkit.block.BlockFace.DOWN).getType().isSolid();
        double deltaX = to.getX() - from.getX();
        double deltaY = to.getY() - from.getY();
        double deltaZ = to.getZ() - from.getZ();
        boolean onSlab = ActiveCalibrationManager.isSlab(player);
        boolean onStairs = ActiveCalibrationManager.isStairs(player);
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());
        long elapsedMillis = profile.recordMovement(now);
        this.calibrationManager.feedMovement(player, deltaX, deltaY, deltaZ, elapsedMillis,
                player.isOnGround(), wasOnGround, onSlab, onStairs);

        // ---- rotation check ----
        float yawDelta = normalizedYawDelta(to.getYaw() - from.getYaw());
        float pitchDelta = to.getPitch() - from.getPitch();
        this.checkRegistry.dispatch(player, new RotationSample(player.getUniqueId(), now, yawDelta, pitchDelta));

        // ---- vertical motion check ----
        double verticalDelta = to.getY() - from.getY();
        boolean verticalFlagged = this.checkRegistry.dispatch(player, new VerticalMotionSample(
                player.getUniqueId(), now, verticalDelta, elapsedMillis,
                player.isOnGround(), player.isFlying(), player.isGliding(), player.isInsideVehicle(),
                player.isInWaterOrRainOrBubbleColumn(), player.isRiptiding()
        ));
        if (verticalFlagged && !this.configManager.passiveMode()) {
            if (profile.canRubberband(now, this.configManager.movementRubberbandCooldownMillis())) {
                event.setCancelled(true);
                profile.markRubberband(now);
                profile.exemptFor(this.configManager.exemptionDurationMillis());
            }
            return;
        }

        // ---- fall-height tracking (feeds FallCheck on landing damage) ----
        if (!player.isOnGround() && !player.isInsideVehicle() && !player.isGliding()
                && !player.isRiptiding() && !player.isSwimming() && !player.isFlying()
                && !player.isInWaterOrRainOrBubbleColumn()) {
            profile.accumulateFall(-verticalDelta);
        } else {
            profile.resetFall();
        }

        // ---- surface interaction checks (step / spider / jesus) ----
        boolean collidedHorizontally = isCollidedHorizontally(player);
        boolean inLiquid = player.isInWaterOrRainOrBubbleColumn();
        boolean onClimbable = touchesClimbable(player);
        this.checkRegistry.dispatch(player, new SurfaceMovementSample(
                player.getUniqueId(), now, elapsedMillis, verticalDelta,
                collidedHorizontally, player.isOnGround(), wasOnGround,
                inLiquid, onClimbable,
                player.isSneaking(), player.isSprinting(), player.isSwimming()
        ));

        // ---- knockback recoil verification ----
        if (this.knockbackTracker != null) {
            KnockbackSample knockbackSample = this.knockbackTracker.feedMovement(
                    player, deltaX, deltaY, deltaZ, collidedHorizontally, inLiquid, onClimbable, now);
            if (knockbackSample != null) {
                boolean knockbackFlagged = this.checkRegistry.dispatch(player, knockbackSample);
                if (knockbackFlagged && !this.configManager.passiveMode() && this.configManager.knockbackCorrectVelocity()) {
                    correctKnockback(player, knockbackSample);
                }
            }
        }

        // ---- timer check ----
        this.checkRegistry.dispatch(player, new TimerSample(player.getUniqueId(), now, elapsedMillis));

        double horizontalDistance = Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        if (horizontalDistance <= 1.0E-7D) {
            return;
        }

        // ---- horizontal movement envelope check ----
        double tickMultiplier = Math.min(this.configManager.maximumMovementTickMultiplier(), elapsedMillis / 50.0D);
        if (elapsedMillis > this.configManager.maximumMovementSampleMillis()) {
            profile.exemptFor(this.configManager.movementEnvironmentExemptionMillis());
            return;
        }
        double predictedLimit = predictedTravelLimit(player, profile, now) * Math.max(0.1D, tickMultiplier);
        MovementSample sample = new MovementSample(player.getUniqueId(), now, horizontalDistance, predictedLimit);

        if (this.checkRegistry.dispatch(player, sample) && !this.configManager.passiveMode()) {
            if (!profile.canRubberband(now, this.configManager.movementRubberbandCooldownMillis())) {
                return;
            }
            event.setCancelled(true);
            profile.markRubberband(now);
            profile.exemptFor(this.configManager.exemptionDurationMillis());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent event) {
        Player player = event.getPlayer();
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());
        long now = System.currentTimeMillis();
        profile.recordServerVelocity(event.getVelocity(), now);
        profile.exemptFor(this.configManager.movementEnvironmentExemptionMillis());

        if (this.knockbackTracker != null
                && profile.hasRecentCombat(now, this.configManager.knockbackCombatCorrelationWindowMillis())) {
            this.knockbackTracker.registerExpectedVelocity(player, event.getVelocity(), now);
            if (this.knockbackSyncService != null && this.knockbackSyncService.isAvailable()) {
                this.knockbackSyncService.sendSync(player);
            } else {
                // No packet-confirmed sync available (ProtocolLib not installed) - open the
                // window immediately rather than never measuring this hit at all. Less precise
                // against in-flight packets, but still functional.
                this.knockbackTracker.openWindow(player.getUniqueId(), now);
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwing(PlayerAnimationEvent event) {
        if (event.getAnimationType() != PlayerAnimationType.ARM_SWING) {
            return;
        }
        Player player = event.getPlayer();
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());
        if (profile.isExempt() || profile.isBypass()) {
            return;
        }
        long now = System.currentTimeMillis();
        profile.recordClick(now);
        this.checkRegistry.dispatch(player, new ClickSample(player.getUniqueId(), now));
    }

    /**
     * Records every damage a player takes (cause + timestamp only) so the knockback check
     * can detect a second, independently-caused damage event landing near a melee hit -
     * see {@link PlayerProfile#hasConflictingDamage}. Deliberately separate from
     * {@link #onFallDamage} and {@link #onDamage}, which have their own cause-specific logic.
     */
    @EventHandler(ignoreCancelled = true)
    public void onAnyDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        this.profileManager.getOrCreate(player.getUniqueId())
                .recordDamage(System.currentTimeMillis(), event.getCause().name());
    }

    @EventHandler(ignoreCancelled = true)
    public void onFallDamage(EntityDamageEvent event) {
        if (event.getCause() != DamageCause.FALL || !(event.getEntity() instanceof Player player)) {
            return;
        }
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());
        double trackedDistance = profile.consumeFallDistance();
        if (trackedDistance <= 0.0D) {
            return;
        }
        this.checkRegistry.dispatch(player, new FallImpactSample(
                player.getUniqueId(), System.currentTimeMillis(), trackedDistance, event.getDamage(),
                player.hasPotionEffect(org.bukkit.potion.PotionEffectType.SLOW_FALLING),
                player.hasPotionEffect(org.bukkit.potion.PotionEffectType.LEVITATION),
                hasFeatherFalling(player)
        ));
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player attacker) || event.getCause() != DamageCause.ENTITY_ATTACK
                || attacker.equals(event.getEntity())) {
            return;
        }

        long now = System.currentTimeMillis();
        this.profileManager.getOrCreate(attacker.getUniqueId()).recordCombat(now);
        Entity target = event.getEntity();
        Location eye = attacker.getEyeLocation();
        BoundingBox box = target.getBoundingBox();
        Vector closestPoint = new Vector(
                clamp(eye.getX(), box.getMinX(), box.getMaxX()),
                clamp(eye.getY(), box.getMinY(), box.getMaxY()),
                clamp(eye.getZ(), box.getMinZ(), box.getMaxZ())
        );
        Vector direction = closestPoint.subtract(eye.toVector());
        double distance = direction.length();
        boolean obstructed = distance > 0.0D
                && eye.getWorld().rayTraceBlocks(eye, direction.normalize(), distance) != null;
        int measuredPing = Math.max(0, attacker.getPing());
        int compensatedPing = Math.min(measuredPing, this.configManager.maximumCompensatedPingMillis());
        double allowance = this.configManager.reachBase()
                + compensatedPing * this.configManager.latencyCompensationPerMillisecond();

        ReachSample sample = new ReachSample(attacker.getUniqueId(), now, distance, allowance, obstructed);
        if (this.checkRegistry.dispatch(attacker, sample) && !this.configManager.passiveMode()) {
            event.setCancelled(true);
        }
    }

    private float normalizedYawDelta(float delta) {
        float normalized = delta % 360.0F;
        if (normalized <= -180.0F) {
            return normalized + 360.0F;
        }
        return normalized > 180.0F ? normalized - 360.0F : normalized;
    }

    private double predictedTravelLimit(Player player, PlayerProfile profile, long now) {
        return MovementSimulator.predictMaxHorizontal(player, profile, this.configManager, now);
    }

    /** True when the player's worn boots carry Feather Falling, which substantially reduces fall damage. */
    private static boolean hasFeatherFalling(Player player) {
        org.bukkit.inventory.ItemStack boots = player.getInventory().getBoots();
        return boots != null && boots.getEnchantments().keySet().stream()
                .anyMatch(enchant -> enchant.getKey().getKey().equalsIgnoreCase("feather_falling"));
    }

    /**
     * Re-applies the recoil the client failed to produce, along the original knockback's
     * horizontal direction, instead of teleporting the player back - this corrects the
     * physics outcome a legitimate client would have produced without a visible rubberband.
     */
    private void correctKnockback(Player player, KnockbackSample sample) {
        double missingHorizontal = Math.max(0.0D, sample.expectedHorizontal() - sample.actualHorizontal());
        double missingVertical = Math.max(0.0D, sample.expectedVertical() - sample.actualVertical());
        if (missingHorizontal <= 1.0E-4D && missingVertical <= 1.0E-4D) {
            return;
        }
        Vector correction = new Vector(
                sample.directionX() * missingHorizontal,
                missingVertical,
                sample.directionZ() * missingHorizontal
        );
        player.setVelocity(player.getVelocity().add(correction));
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    /**
     * Approximates a horizontal-collision flag without NMS by probing the four
     * cardinal blocks at the player's body and head height for solid, non-passable
     * geometry immediately adjacent to their bounding box.
     */
    private static boolean isCollidedHorizontally(Player player) {
        BoundingBox box = player.getBoundingBox();
        double[] xs = {box.getMinX() - 0.05D, box.getMaxX() + 0.05D};
        double[] zs = {box.getMinZ() - 0.05D, box.getMaxZ() + 0.05D};
        double midY = box.getMinY() + (box.getMaxY() - box.getMinY()) * 0.5D;
        org.bukkit.World world = player.getWorld();
        for (double x : xs) {
            for (double z : zs) {
                org.bukkit.block.Block block = world.getBlockAt(
                        (int) Math.floor(x), (int) Math.floor(midY), (int) Math.floor(z));
                if (block.getType().isSolid() && !block.isPassable()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True when the player currently occupies a block that vanilla treats as climbable. */
    private static boolean touchesClimbable(Player player) {
        org.bukkit.Material type = player.getLocation().getBlock().getType();
        String name = type.name();
        return name.equals("LADDER") || name.equals("VINE") || name.equals("SCAFFOLDING")
                || name.equals("TWISTING_VINES") || name.equals("TWISTING_VINES_PLANT")
                || name.equals("WEEPING_VINES") || name.equals("WEEPING_VINES_PLANT")
                || name.equals("CAVE_VINES") || name.equals("CAVE_VINES_PLANT");
    }
}