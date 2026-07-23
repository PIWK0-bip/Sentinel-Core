package com.skripted.sentinelcore.calibration;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Fixed-capacity ring buffer of (player, value) samples used to compute
 * population-level percentiles for one {@link CalibrationKey}.
 *
 * <p>Deliberately holds samples from many distinct players rather than a
 * single session, so that {@link GlobalCalibrationService} cannot be
 * calibrated by one player's behaviour alone. Every read method requires a
 * minimum distinct-player count to be meaningful; enforcing that is the
 * caller's responsibility via {@link #distinctPlayers()}.</p>
 */
final class PopulationWindow {
    private final int capacity;
    private final UUID[] owners;
    private final double[] values;
    private int size;
    private int nextIndex;
    private final Map<UUID, Integer> perPlayerCounts = new HashMap<>();

    PopulationWindow(int capacity) {
        this.capacity = Math.max(16, capacity);
        this.owners = new UUID[this.capacity];
        this.values = new double[this.capacity];
    }

    synchronized void add(UUID owner, double value) {
        if (owner == null || !Double.isFinite(value)) {
            return;
        }

        if (this.size == this.capacity) {
            UUID evictedOwner = this.owners[this.nextIndex];
            Integer count = this.perPlayerCounts.get(evictedOwner);
            if (count != null) {
                if (count <= 1) {
                    this.perPlayerCounts.remove(evictedOwner);
                } else {
                    this.perPlayerCounts.put(evictedOwner, count - 1);
                }
            }
        } else {
            this.size++;
        }

        this.owners[this.nextIndex] = owner;
        this.values[this.nextIndex] = value;
        this.nextIndex = (this.nextIndex + 1) % this.capacity;
        this.perPlayerCounts.merge(owner, 1, Integer::sum);
    }

    synchronized int size() {
        return this.size;
    }

    synchronized int distinctPlayers() {
        return this.perPlayerCounts.size();
    }

    synchronized Set<UUID> distinctOwners() {
        return new HashSet<>(this.perPlayerCounts.keySet());
    }

    synchronized int samplesFor(UUID owner) {
        return this.perPlayerCounts.getOrDefault(owner, 0);
    }

    /**
     * Returns the value at the given percentile (0-100) across the whole
     * population window, or {@link Double#NaN} if the window is empty.
     */
    synchronized double percentile(double p) {
        if (this.size == 0) {
            return Double.NaN;
        }
        double[] copy = Arrays.copyOf(this.values, this.size);
        Arrays.sort(copy);
        double bounded = Math.max(0.0D, Math.min(100.0D, p));
        int rank = (int) Math.ceil(bounded / 100.0D * this.size) - 1;
        return copy[Math.max(0, Math.min(this.size - 1, rank))];
    }

    synchronized double[] valuesFor(UUID owner) {
        int count = samplesFor(owner);
        if (count == 0) {
            return new double[0];
        }
        double[] out = new double[count];
        int index = 0;
        for (int i = 0; i < this.size; i++) {
            if (owner.equals(this.owners[i])) {
                out[index++] = this.values[i];
            }
        }
        return out;
    }

    synchronized void clear() {
        this.size = 0;
        this.nextIndex = 0;
        this.perPlayerCounts.clear();
    }
}
