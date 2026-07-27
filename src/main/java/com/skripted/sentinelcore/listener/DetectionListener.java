package com.skripted.sentinelcore.listener;

import com.skripted.sentinelcore.calibration.ActiveCalibrationManager;
import com.skripted.sentinelcore.check.CheckRegistry;
import com.skripted.sentinelcore.check.impl.BlinkSample;
import com.skripted.sentinelcore.check.impl.ClickSample;
import com.skripted.sentinelcore.check.impl.FallImpactSample;
import com.skripted.sentinelcore.check.impl.KnockbackSample;
import com.skripted.sentinelcore.check.impl.MovementSample;
import com.skripted.sentinelcore.check.impl.MovementSimulator;
import com.skripted.sentinelcore.check.impl.BlockReachSample;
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
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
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

        // ---- network instability safety net ----
        // Two independent symptoms of a connection stall/timeout, checked before any
        // check below runs a dispatch for this event:
        //  1) Player#getPing() jumping sharply (cheap cached-field read, no round trip).
        //  2) The gap since the player's last processed movement tick being abnormally
        //     large - the tell-tale sign that this event is the client "catching up" by
        //     flushing everything it queued while stalled (movement, but also the look
        //     and attack packets bundled with it, e.g. a forced view-snap while fighting
        //     a teleporting Enderman).
        // Previously this second check ran near the bottom of the method, after rotation/
        // vertical/surface/knockback/timer had already scored this exact burst tick - by
        // the time the exemption was granted it only protected *future* ticks, not the one
        // that revealed the burst. Both checks now run first, and on detection we (a) grant
        // the same forward exemption used for teleports/vehicle exits, (b) skip every check
        // dispatch for this event outright, and (c) proactively dampen (not erase - just
        // reward, same mechanism used elsewhere for legitimate behavior) whatever evidence
        // the rotation/reach/click/knockback checks may already have recorded a moment
        // earlier from attack or swing packets that arrived in the same burst just before
        // this move event, since Bukkit doesn't guarantee packet-type ordering within a tick.
        int currentPing = Math.max(0, player.getPing());
        boolean pingSpiked = profile.recordPingAndCheckSpike(currentPing, this.configManager.movementPingSpikeDeltaMillis());
        boolean elapsedGapExceeded = elapsedMillis > this.configManager.maximumMovementSampleMillis();
        if (pingSpiked || elapsedGapExceeded) {
            long exemptionMillis = pingSpiked
                    ? this.configManager.movementPingSpikeExemptionMillis()
                    : this.configManager.movementEnvironmentExemptionMillis();
            profile.exemptFor(exemptionMillis);
            this.checkRegistry.dampenAfterNetworkInstability(player);

            // ---- blink (client packet freeze) detection ----
            // A ping spike already explains an ordinary connection stall - only a gap
            // that occurs WITHOUT one is a genuine "blink" symptom (client withheld
            // packets while claiming a stable connection). Accumulate proportional
            // evidence on the decaying profile counter; only dispatch once sustained/
            // repeated freezing has pushed it past the configured threshold, so a
            // single stutter never flags.
            long blinkGapMillis = this.configManager.blinkGapMs();
            if (!pingSpiked && elapsedMillis >= blinkGapMillis) {
                double gapEvidence = elapsedMillis / (double) Math.max(1L, blinkGapMillis);
                profile.accumulateBlinkViolation(gapEvidence);
                if (profile.getBlinkViolations() >= this.configManager.blinkViolationThreshold()) {
                    this.checkRegistry.dispatch(player, new BlinkSample(player.getUniqueId(), now, elapsedMillis));
                }
            }
            return;
        }

        // ---- rotation check ----
        float yawDelta = normalizedYawDelta(to.getYaw() - from.getYaw());
        float pitchDelta = to.getPitch() - from.getPitch();
        this.checkRegistry.dispatch(player, new RotationSample(player.getUniqueId(), now, yawDelta, pitchDelta));

        // ---- vertical motion / flight / ground-spoof checks ----
        double verticalDelta = to.getY() - from.getY();
        boolean physicalGroundContact = hasPhysicalGroundContact(player);

        // Mark the exact tick a sprinting player leaves the ground, so MovementSimulator
        // can grant a short tolerance window for vanilla's one-time sprint-jump lunge
        // (see MovementSimulator.SPRINT_JUMP_LUNGE_BOOST) on the takeoff tick that follows.
        if (wasOnGround && !player.isOnGround() && player.isSprinting()) {
            profile.markSprintJump(now);
        }
        boolean touchingLadderWebWater = touchesClimbable(player) || isInCobweb(player)
                || player.isInWaterOrRainOrBubbleColumn();

        // Slime Block / Bed underfoot legitimately produces a bounce that looks like a
        // sudden, physics-breaking vY reversal - grant grace proactively rather than try
        // to reverse-engineer the exact bounce formula from a single tick's delta.
        if (isOnBounceSurface(player)) {
            profile.grantVerticalGrace(this.configManager.verticalGraceBounceMillis());
        }

        double lastVerticalDelta = profile.getLastVerticalDelta();
        boolean hasVerticalGrace = profile.hasVerticalGrace(now);
        boolean verticalFlagged = this.checkRegistry.dispatch(player, new VerticalMotionSample(
                player.getUniqueId(), now, verticalDelta, elapsedMillis,
                player.isOnGround(), player.isFlying(), player.isGliding(), player.isInsideVehicle(),
                player.isInWaterOrRainOrBubbleColumn(), player.isRiptiding(),
                physicalGroundContact, touchingLadderWebWater, lastVerticalDelta, hasVerticalGrace
        ));
        profile.recordVerticalDelta(verticalDelta);

        // Track the last confirmed-legitimate grounded location so a later Flight/
        // GroundSpoof correction has somewhere safe to revert to (Rule 4).
        if (physicalGroundContact && player.isOnGround() && !verticalFlagged) {
            profile.recordSafeGroundLocation(to);
        }

        if (verticalFlagged && !this.configManager.passiveMode()) {
            Location safeGround = profile.safeGroundLocation();
            if (profile.canRubberband(now, this.configManager.movementRubberbandCooldownMillis())) {
                if (safeGround != null) {
                    player.teleport(safeGround);
                } else {
                    event.setCancelled(true);
                }
                profile.markRubberband(now);
                profile.exemptFor(this.configManager.exemptionDurationMillis());
                profile.grantVerticalGrace(this.configManager.exemptionDurationMillis());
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

        // Rule 3: any server-issued velocity (melee knockback, explosions, Wind Charge,
        // etc.) grants a vertical grace window scaled to how strong the impulse was -
        // a shove barely disturbs the trajectory, an explosion launch takes longer to settle.
        double impulseMagnitude = event.getVelocity().length();
        long graceMillis = Math.max(
                this.configManager.verticalGraceKnockbackMinimumMillis(),
                Math.min(this.configManager.verticalGraceKnockbackMaximumMillis(),
                        (long) (impulseMagnitude * this.configManager.verticalGraceKnockbackMillisPerUnit()))
        );
        profile.grantVerticalGrace(graceMillis);

        if (this.knockbackTracker != null
                && profile.hasRecentCombat(now, this.configManager.knockbackCombatCorrelationWindowMillis())) {
            this.knockbackTracker.registerExpectedVelocity(player, event.getVelocity(), now);
            if (this.knockbackSyncService != null && this.knockbackSyncService.isAvailable()) {
                this.knockbackSyncService.sendSync(player);
            } else {
                // No packet-confirmed sync available (packetevents not installed) - open the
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

        // The 3D vector from the attacker's eye to the nearest point on the victim's
        // bounding box - i.e. the true "reach" distance, not the flat eye-to-eye or
        // eye-to-feet distance that under/over-estimates depending on stance.
        Vector closestPoint = new Vector(
                clamp(eye.getX(), box.getMinX(), box.getMaxX()),
                clamp(eye.getY(), box.getMinY(), box.getMaxY()),
                clamp(eye.getZ(), box.getMinZ(), box.getMaxZ())
        );
        Vector direction = closestPoint.subtract(eye.toVector());
        double distance = direction.length();
        boolean obstructed = distance > 0.0D
                && eye.getWorld().rayTraceBlocks(eye, direction.normalize(), distance) != null;

        // Both the attacker's and the victim's ping widen the legitimate window: the
        // attacker's client renders the victim at a stale (usually closer) position,
        // and the victim's own movement packets lag the server by their own ping too.
        // Compensating only for the attacker would false-flag high-ping victims who
        // are legitimately still "in view" of the attacker's outdated client render.
        int attackerPing = Math.max(0, attacker.getPing());
        int victimPing = target instanceof Player victim ? Math.max(0, victim.getPing()) : 0;
        int rawCombinedPing = attackerPing + victimPing;
        int compensatedPing = Math.min(rawCombinedPing, this.configManager.maximumCompensatedPingMillis());
        double allowance = this.configManager.reachBase()
                + compensatedPing * this.configManager.latencyCompensationPerMillisecond();

        // Purely informational: how far outside the raw (uncompensated) base allowance this
        // hit landed, surfaced to staff as "hitbox_dev" so they can eyeball whether a flag is
        // a hair over the vanilla limit (likely lag/hitbox tick timing) or a large jump (likely
        // a reach hack), independent of how much ping compensation was granted.
        double hitboxDeviation = Math.max(0.0D, distance - this.configManager.reachBase());

        ReachSample sample = new ReachSample(attacker.getUniqueId(), now, distance, allowance, obstructed,
                compensatedPing, hitboxDeviation);
        if (this.checkRegistry.dispatch(attacker, sample) && !this.configManager.passiveMode()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        handleBlockReach(event.getPlayer(), event.getBlockPlaced().getLocation(), true, event);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        handleBlockReach(event.getPlayer(), event.getBlock().getLocation(), false, event);
    }

    /**
     * Shared block-interaction reach check: measures the 3D distance from the player's
     * eye to the center of the target block. Vanilla's block interaction range is ~4.5
     * blocks (creative players get a slightly longer effective range client-side, but
     * the server-authoritative geometry check below applies the same base allowance and
     * relies on ping compensation, exactly like combat reach, to absorb legitimate latency).
     */
    private void handleBlockReach(Player player, Location blockLocation, boolean placing,
                                   org.bukkit.event.Cancellable event) {
        PlayerProfile profile = this.profileManager.getOrCreate(player.getUniqueId());
        if (profile.isExempt() || profile.isBypass()) {
            return;
        }

        long now = System.currentTimeMillis();
        Location eye = player.getEyeLocation();
        Vector blockCenter = new Vector(
                blockLocation.getBlockX() + 0.5D,
                blockLocation.getBlockY() + 0.5D,
                blockLocation.getBlockZ() + 0.5D
        );
        double distance = blockCenter.subtract(eye.toVector()).length();

        int measuredPing = Math.max(0, player.getPing());
        int compensatedPing = Math.min(measuredPing, this.configManager.maximumCompensatedPingMillis());
        double allowance = this.configManager.blockReachBase()
                + compensatedPing * this.configManager.latencyCompensationPerMillisecond();

        BlockReachSample sample = new BlockReachSample(player.getUniqueId(), now, distance, allowance,
                compensatedPing, placing);
        if (this.checkRegistry.dispatch(player, sample) && !this.configManager.passiveMode()) {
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

    /**
     * Ground State Verification (Rule 1): probes the player's bounding-box footprint at
     * {@code y - 0.001} for solid, non-passable collision - the server's own ground truth,
     * independent of whatever {@code onGround} the client packet claims.
     */
    private static boolean hasPhysicalGroundContact(Player player) {
        BoundingBox box = player.getBoundingBox();
        double probeY = box.getMinY() - 0.001D;
        org.bukkit.World world = player.getWorld();
        double[] xs = {box.getMinX() + 0.001D, box.getMaxX() - 0.001D};
        double[] zs = {box.getMinZ() + 0.001D, box.getMaxZ() - 0.001D};
        for (double x : xs) {
            for (double z : zs) {
                int blockY = (int) Math.floor(probeY);
                org.bukkit.block.Block block = world.getBlockAt((int) Math.floor(x), blockY, (int) Math.floor(z));
                if (block.getType().isSolid() && !block.isPassable()) {
                    return true;
                }
                // Fences, fence gates, and walls have a collision box 1.5 blocks tall even
                // though they only occupy a single Y-level of block space. A player standing
                // on top of one has their feet inside the block ABOVE it, which is air by
                // material type - a naive single-layer probe misreads that as no ground.
                org.bukkit.block.Block below = block.getRelative(org.bukkit.block.BlockFace.DOWN);
                if (isTallCollisionMaterial(below.getType())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Fences, fence gates, and walls: vanilla collision height of 1.5 blocks despite occupying one Y-level. */
    private static boolean isTallCollisionMaterial(Material material) {
        String name = material.name();
        return name.endsWith("_FENCE") || name.endsWith("_FENCE_GATE") || name.endsWith("_WALL");
    }

    /** True when the player occupies a cobweb - vanilla near-freezes vertical (and horizontal) motion here. */
    private static boolean isInCobweb(Player player) {
        return player.getLocation().getBlock().getType().name().equals("COBWEB");
    }

    /**
     * True when a Slime Block or Bed is directly beneath the player - both produce a
     * vanilla bounce (Rule 3) that a naive vY projection would otherwise misread as a
     * physics-breaking reversal.
     */
    private static boolean isOnBounceSurface(Player player) {
        org.bukkit.block.Block below = player.getLocation().getBlock().getRelative(org.bukkit.block.BlockFace.DOWN);
        String name = below.getType().name();
        return name.equals("SLIME_BLOCK") || name.endsWith("_BED");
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