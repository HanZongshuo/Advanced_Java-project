/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.time;

import java.util.Objects;
import java.util.function.LongSupplier;

/** Uses a monotonic source so delayed UI callbacks do not lose elapsed time. */
public final class SimulationClock implements TimeController {
    private final LongSupplier nanos;
    private long previous;
    private double fraction;

    public SimulationClock() { this(System::nanoTime); }
    public SimulationClock(LongSupplier nanos) {
        this.nanos = Objects.requireNonNull(nanos);
        reset();
    }

    @Override public long elapsedSeconds(double multiplier) {
        validate(0, multiplier);
        long now = nanos.getAsLong();
        double elapsed = Math.max(0, now - previous) / 1_000_000_000.0;
        previous = now;
        return advance(elapsed, multiplier);
    }

    public long advance(double realSeconds, double multiplier) {
        validate(realSeconds, multiplier);
        double total = fraction + realSeconds * multiplier;
        if (!Double.isFinite(total) || total >= Long.MAX_VALUE) throw new IllegalArgumentException("Clock interval is too large");
        long seconds = (long) total;
        fraction = total - seconds;
        return seconds;
    }

    private static void validate(double elapsed, double multiplier) {
        if (!Double.isFinite(elapsed) || !Double.isFinite(multiplier) || elapsed < 0 || multiplier < 0)
            throw new IllegalArgumentException("Invalid clock rate");
    }

    @Override public void reset() { fraction = 0; previous = nanos.getAsLong(); }
}
