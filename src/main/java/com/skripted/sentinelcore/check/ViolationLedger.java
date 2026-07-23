package com.skripted.sentinelcore.check;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

/**
 * Bounded in-memory evidence history. The ledger deliberately retains resolved
 * records rather than raw packets, keeping staff diagnostics useful without
 * retaining unbounded player data or adding hot-path I/O.
 */
public final class ViolationLedger implements ViolationPipeline {
    private final int capacity;
    private final Deque<ViolationRecord> records = new ArrayDeque<>();

    public ViolationLedger(int capacity) {
        this.capacity = Math.max(128, capacity);
    }

    @Override
    public synchronized void accept(ViolationRecord record) {
        if (record == null || record.evidence() <= 0.0D) {
            return;
        }

        this.records.addFirst(record);
        while (this.records.size() > this.capacity) {
            this.records.removeLast();
        }
    }

    public synchronized List<ViolationRecord> recent() {
        return List.copyOf(this.records);
    }

    public synchronized List<ViolationRecord> recent(UUID playerId, int limit) {
        if (playerId == null || limit <= 0) {
            return List.of();
        }

        return this.records.stream()
                .filter(record -> playerId.equals(record.playerId()))
                .limit(limit)
                .toList();
    }

    public synchronized void clear() {
        this.records.clear();
    }
}