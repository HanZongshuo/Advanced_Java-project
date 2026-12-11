/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.time;

public final class SimulationClock {

    private double fraction;
    public long advance(double realSeconds, double multiplier) {
        if (!Double.isFinite(realSeconds)
                || !Double.isFinite(multiplier)
                || realSeconds < 0
                || multiplier < 0)
            throw new IllegalArgumentException("Invalid clock rate");

        fraction += realSeconds * multiplier;
        long seconds = (long) fraction;
        fraction -= seconds;
        return seconds;
    }
    public void reset() {fraction = 0;}
}
