package com.skripted.sentinelcore.calibration;

/**
 * Immutable capture of one movement tick during an active calibration session,
 * including all environmental state needed to classify the movement type for
 * separate baseline computation.
 */
public record MovementSnapshot(
        long timestamp,
        double deltaX,
        double deltaY,
        double deltaZ,
        double horizontalDistance,
        double verticalVelocity,
        boolean onGround,
        boolean onGroundPrevious,
        boolean inWater,
        boolean inLava,
        boolean onSlab,
        boolean onStairs,
        boolean climbing,
        boolean jumping,
        boolean falling,
        boolean insideVehicle,
        boolean gliding,
        boolean riptiding,
        boolean swimming,
        long elapsedMillis
) {

    public double horizontalSpeedNormalised() {
        return this.horizontalDistance / Math.max(1.0D, this.elapsedMillis / 50.0D);
    }

    public double verticalSpeedNormalised() {
        return this.verticalVelocity / Math.max(1.0D, this.elapsedMillis / 50.0D);
    }

    public boolean inFluid() {
        return this.inWater || this.inLava;
    }

    public boolean normalGroundMovement() {
        return this.onGround
                && !this.inFluid()
                && !this.insideVehicle
                && !this.gliding
                && !this.climbing
                && !this.riptiding;
    }
}