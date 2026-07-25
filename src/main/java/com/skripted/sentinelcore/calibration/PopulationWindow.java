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
    private final long[] timestamps;
    private int size;
    private int nextIndex;
    private final Map<UUID, Integer> perPlayerCounts = new HashMap<>();

    PopulationWindow(int capacity) {
        this.capacity = Math.max(16, capacity);
        this.owners = new UUID[this.capacity];
        this.values = new double[this.capacity];
        this.timestamps = new long[this.capacity];
    }

    synchronized void add(UUID owner, double value) {
        add(owner, value, System.currentTimeMillis());
    }

    synchronized void add(UUID owner, double value, long now) {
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
        this.timestamps[this.nextIndex] = now;
        this.nextIndex = (this.nextIndex + 1) % this.capacity;
        this.perPlayerCounts.merge(owner, 1, Integer::sum);
    }

    /**
     * Drops every sample older than {@code maxAgeMillis}. This is a compaction,
     * not a ring-buffer eviction: remaining samples are repacked to the front
     * of the arrays in their original relative order so indices stay contiguous
     * for {@link #percentile(double)} and {@link #valuesFor(UUID)}.
     *
     * <p>Without this, a low-population or low-traffic server could keep
     * multi-day-old samples influencing today's thresholds indefinitely,
     * since ring-buffer capacity alone might never fill up.</p>
     */
    synchronized boolean purgeExpired(long now, long maxAgeMillis) {
        if (maxAgeMillis <= 0L || this.size == 0) {
            return false;
        }
        long cutoff = now - maxAgeMillis;

        // Oldest-first walk of the logical (unwrapped) order.
        int oldestIndex = (this.nextIndex - this.size + this.capacity) % this.capacity;
        UUID[] keptOwners = new UUID[this.size];
        double[] keptValues = new double[this.size];
        long[] keptTimestamps = new long[this.size];
        int kept = 0;
        boolean removedAny = false;

        for (int i = 0; i < this.size; i++) {
            int index = (oldestIndex + i) % this.capacity;
            if (this.timestamps[index] < cutoff) {
                removedAny = true;
                continue;
            }
            keptOwners[kept] = this.owners[index];
            keptValues[kept] = this.values[index];
            keptTimestamps[kept] = this.timestamps[index];
            kept++;
        }

        if (!removedAny) {
            return false;
        }

        this.perPlayerCounts.clear();
        for (int i = 0; i < kept; i++) {
            this.owners[i] = keptOwners[i];
            this.values[i] = keptValues[i];
            this.timestamps[i] = keptTimestamps[i];
            this.perPlayerCounts.merge(keptOwners[i], 1, Integer::sum);
        }
        this.size = kept;
        this.nextIndex = kept % this.capacity;
        return true;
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
