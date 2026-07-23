package com.skripted.sentinelcore.check;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

public final class CheckProfiler {
    private final Map<String, Timing> timings = new ConcurrentHashMap<>();

    public void record(String checkId, long elapsedNanos) {
        if (elapsedNanos < 0L) {
            return;
        }

        this.timings.computeIfAbsent(checkId, ignored -> new Timing()).record(elapsedNanos);
    }

    public Map<String, CheckTiming> snapshot() {
        Map<String, CheckTiming> snapshot = new LinkedHashMap<>();
        this.timings.entrySet().stream()
                .map(entry -> Map.entry(entry.getKey(), entry.getValue().snapshot()))
                .sorted(Comparator.<Map.Entry<String, CheckTiming>>comparingDouble(entry -> entry.getValue().averageMicros()).reversed())
                .forEach(entry -> snapshot.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(snapshot);
    }

    public void clear() {
        this.timings.clear();
    }

    private static final class Timing {
        private final LongAdder invocations = new LongAdder();
        private final LongAdder totalNanos = new LongAdder();
        private final AtomicLong maximumNanos = new AtomicLong();

        // Package-private on purpose: avoids relying on JDK 11+ nestmate
        // (NestHost/NestMembers) private-member access, which maven-shade-plugin
        // can corrupt when relocating/rewriting classes during the shaded-jar
        // build. That mismatch caused IllegalAccessError at runtime on the
        // paper loader even though the source access was valid at compile time.
        Timing() {
        }

        void record(long elapsedNanos) {
            this.invocations.increment();
            this.totalNanos.add(elapsedNanos);
            this.maximumNanos.accumulateAndGet(elapsedNanos, Math::max);
        }

        CheckTiming snapshot() {
            long count = this.invocations.sum();
            long total = this.totalNanos.sum();
            return new CheckTiming(
                    count,
                    count == 0L ? 0.0D : total / (double) count / 1_000.0D,
                    this.maximumNanos.get() / 1_000L
            );
        }
    }

    public record CheckTiming(long invocations, double averageMicros, long maximumMicros) {
    }
}