package com.skripted.sentinelcore.profile;

/**
 * Fixed-capacity primitive ring buffer with allocation-free descriptive
 * statistics for hot-path player observations.
 */
public final class NumericWindow {
    private final double[] values;
    private int size;
    private int nextIndex;
    private double sum;
    private double sumSquares;

    public NumericWindow(int capacity) {
        this.values = new double[Math.max(8, capacity)];
    }

    public void add(double value) {
        if (!Double.isFinite(value)) {
            return;
        }

        if (this.size == this.values.length) {
            double evicted = this.values[this.nextIndex];
            this.sum -= evicted;
            this.sumSquares -= evicted * evicted;
        } else {
            this.size++;
        }

        this.values[this.nextIndex] = value;
        this.sum += value;
        this.sumSquares += value * value;
        this.nextIndex = (this.nextIndex + 1) % this.values.length;
    }

    public int size() {
        return this.size;
    }

    public boolean isEmpty() {
        return this.size == 0;
    }

    public double get(int index) {
        if (index < 0 || index >= this.size) {
            throw new IndexOutOfBoundsException("index=" + index + ", size=" + this.size);
        }

        int oldestIndex = this.size == this.values.length ? this.nextIndex : 0;
        return this.values[(oldestIndex + index) % this.values.length];
    }

    public double average() {
        return this.size == 0 ? 0.0D : this.sum / this.size;
    }

    public double standardDeviation() {
        if (this.size < 2) {
            return 0.0D;
        }

        double mean = average();
        double variance = Math.max(0.0D, this.sumSquares / this.size - mean * mean);
        return Math.sqrt(variance);
    }

    public double autocorrelation(int lag) {
        if (lag <= 0 || lag >= this.size || this.size < 3) {
            return 0.0D;
        }

        double mean = average();
        double numerator = 0.0D;
        double denominator = 0.0D;
        for (int index = 0; index < this.size - lag; index++) {
            numerator += (get(index) - mean) * (get(index + lag) - mean);
        }
        for (int index = 0; index < this.size; index++) {
            double deviation = get(index) - mean;
            denominator += deviation * deviation;
        }
        return denominator <= 1.0E-12D ? 0.0D : Math.max(-1.0D, Math.min(1.0D, numerator / denominator));
    }

    public double dominantPeriodicity() {
        if (this.size < 8) {
            return 0.0D;
        }

        int maximumLag = Math.min(32, this.size / 2);
        double strongest = 0.0D;
        for (int lag = 2; lag <= maximumLag; lag++) {
            strongest = Math.max(strongest, autocorrelation(lag));
        }
        return strongest;
    }

    public double skewness() {
        if (this.size < 3) {
            return 0.0D;
        }

        double standardDeviation = standardDeviation();
        if (standardDeviation <= 1.0E-9D) {
            return 0.0D;
        }

        double mean = average();
        double thirdMoment = 0.0D;
        for (int index = 0; index < this.size; index++) {
            double normalized = (get(index) - mean) / standardDeviation;
            thirdMoment += normalized * normalized * normalized;
        }
        return thirdMoment / this.size;
    }

    public double excessKurtosis() {
        if (this.size < 4) {
            return 0.0D;
        }

        double standardDeviation = standardDeviation();
        if (standardDeviation <= 1.0E-9D) {
            return 0.0D;
        }

        double mean = average();
        double fourthMoment = 0.0D;
        for (int index = 0; index < this.size; index++) {
            double normalized = (get(index) - mean) / standardDeviation;
            fourthMoment += normalized * normalized * normalized * normalized;
        }
        return fourthMoment / this.size - 3.0D;
    }

    public void clear() {
        this.size = 0;
        this.nextIndex = 0;
        this.sum = 0.0D;
        this.sumSquares = 0.0D;
    }
}