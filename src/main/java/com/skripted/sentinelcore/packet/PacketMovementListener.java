package com.skripted.sentinelcore.packet;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerPosition;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerPositionAndRotation;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerRotation;
import com.skripted.sentinelcore.profile.PlayerProfile;
import com.skripted.sentinelcore.profile.ProfileManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Captures serverbound flying packets directly off the Netty decode thread via
 * PacketEvents, bypassing Bukkit's {@code PlayerMoveEvent} entirely. PacketEvents
 * dispatches {@code PacketReceiveEvent} on the connection's own thread for
 * throughput. Every method here must stay allocation-light and must never
 * touch Bukkit API objects that aren't thread-safe; it only ever builds an
 * immutable {@link RawMovementState} and enqueues it. Consuming checks drain
 * the queue on the main thread once per tick.
 */
public final class PacketMovementListener extends PacketListenerAbstract {
    private final ProfileManager profileManager;

    public PacketMovementListener(ProfileManager profileManager) {
        super(PacketListenerPriority.MONITOR);
        this.profileManager = profileManager;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (!isFlyingPacket(event.getPacketType())) {
            return;
        }

        Player player = getPlayerSafely(event);
        if (player == null) {
            return;
        }

        PlayerProfile profile = this.profileManager.get(player.getUniqueId());
        if (profile == null) {
            // Profile is created on join by SessionListener; a packet arriving before
            // that (or after the profile was already torn down on quit) is discarded
            // rather than risking profile creation off the main thread.
            return;
        }

        profile.enqueueRawMovement(readState(event));
    }

    /**
     * The four client movement packets are NOT variants of one wrapper with
     * optional fields - they're a real class hierarchy, and only the leaf
     * type actually carrying the data exposes the matching getter:
     *
     * <pre>
     * WrapperPlayClientPlayerFlying                 -> onGround only
     *   └─ WrapperPlayClientPlayerPosition           -> + position
     *        └─ WrapperPlayClientPlayerPositionAndRotation -> + yaw/pitch
     *   └─ WrapperPlayClientPlayerRotation           -> + yaw/pitch, no position
     * </pre>
     *
     * Dispatch on the concrete packet type first, then read only the fields
     * that type is guaranteed to have. Reaching for {@code getPosition()} on
     * a plain {@code WrapperPlayClientPlayerFlying} object won't compile,
     * because a PLAYER_FLYING packet never carries a position on the wire.
     */
    private static RawMovementState readState(PacketReceiveEvent event) {
        var type = event.getPacketType();

        if (type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION) {
            WrapperPlayClientPlayerPositionAndRotation wrapper = new WrapperPlayClientPlayerPositionAndRotation(event);
            Vector3d position = wrapper.getPosition();
            return new RawMovementState(
                    position.getX(), position.getY(), position.getZ(),
                    wrapper.getYaw(), wrapper.getPitch(),
                    wrapper.isOnGround(),
                    true, true,
                    System.nanoTime()
            );
        }

        if (type == PacketType.Play.Client.PLAYER_POSITION) {
            WrapperPlayClientPlayerPosition wrapper = new WrapperPlayClientPlayerPosition(event);
            Vector3d position = wrapper.getPosition();
            return new RawMovementState(
                    position.getX(), position.getY(), position.getZ(),
                    0.0F, 0.0F,
                    wrapper.isOnGround(),
                    true, false,
                    System.nanoTime()
            );
        }

        if (type == PacketType.Play.Client.PLAYER_ROTATION) {
            WrapperPlayClientPlayerRotation wrapper = new WrapperPlayClientPlayerRotation(event);
            return new RawMovementState(
                    0.0D, 0.0D, 0.0D,
                    wrapper.getYaw(), wrapper.getPitch(),
                    wrapper.isOnGround(),
                    false, true,
                    System.nanoTime()
            );
        }

        // PLAYER_FLYING - onGround-only heartbeat packet, no position/rotation at all.
        WrapperPlayClientPlayerFlying wrapper = new WrapperPlayClientPlayerFlying(event);
        return new RawMovementState(
                0.0D, 0.0D, 0.0D,
                0.0F, 0.0F,
                wrapper.isOnGround(),
                false, false,
                System.nanoTime()
        );
    }

    private static boolean isFlyingPacket(com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon type) {
        return type == PacketType.Play.Client.PLAYER_POSITION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION
                || type == PacketType.Play.Client.PLAYER_ROTATION
                || type == PacketType.Play.Client.PLAYER_FLYING;
    }

    /**
     * PacketEvents hands back its own {@link User} on the event, not a Bukkit
     * {@link Player}, so the UUID has to be resolved through Bukkit's online
     * player map. This is a plain, thread-safe lookup (no Bukkit API object is
     * mutated), so it's safe to call from the Netty thread this listener runs on.
     */
    private static Player getPlayerSafely(PacketReceiveEvent event) {
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return null;
        }
        return Bukkit.getPlayer(user.getUUID());
    }
}
