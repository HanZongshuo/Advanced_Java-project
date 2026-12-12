/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.util.Random;

public final class TravelTimeCalculator {

    private static final double SPEED = 15.0 / 3.6;
    private static final int BASE_SECONDS = 30;
    private static final int EXTRA_DELAY = 300;

    private TravelTimeCalculator() {
    }

    public static double expectedSeconds(double distance, double occupancy) {
        distance = Math.max(0, distance);
        occupancy = Math.max(0, Math.min(1, occupancy));
        return (BASE_SECONDS + distance / SPEED)
                * (1 + 0.8 * occupancy);
    }

    public static int travelSeconds(
            double distance,
            double occupancy,
            boolean delayed,
            long seed) {

        Random random = new Random(seed);
        double factor = 0.9 + random.nextDouble() * 0.2;
        int seconds = (int) Math.ceil(expectedSeconds(distance, occupancy) * factor
        );
        return seconds + (delayed ? EXTRA_DELAY : 0);
    }

    public static int timeoutSeconds(double distance, double occupancy) {
        return (int) Math.ceil(expectedSeconds(distance, occupancy) * 1.5 + 60);
    }
}
