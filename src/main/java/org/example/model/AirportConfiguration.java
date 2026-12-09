/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

import java.util.Collections;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;

/** The layout and operating settings loaded at startup. */
public record AirportConfiguration(
        String airportId,
        String name,
        Settings settings,
        Map<String, Terminal> terminals,
        Map<String, ParkingZone> zones,
        Map<String, ParkingLane> lanes,
        Map<String, ParkingSpot> spots,
        Map<String, Map<String, Integer>> walkingDistancesBySpot
) {
    public AirportConfiguration {
        terminals = sortedCopy(terminals);
        zones = sortedCopy(zones);
        lanes = sortedCopy(lanes);
        spots = sortedCopy(spots);

        Map<String, Map<String, Integer>> distances = new TreeMap<>();
        walkingDistancesBySpot.forEach((spotId, byTerminal) ->
                distances.put(spotId, sortedCopy(byTerminal)));
        walkingDistancesBySpot = Collections.unmodifiableMap(distances);
    }

    private static <V> Map<String, V> sortedCopy(Map<String, V> source) {
        return Collections.unmodifiableMap(new TreeMap<>(source));
    }

    public OptionalInt walkingDistanceMeters(String spotId, String terminalId) {
        Integer distance = walkingDistancesBySpot.getOrDefault(spotId, Map.of()).get(terminalId);
        return distance == null ? OptionalInt.empty() : OptionalInt.of(distance);
    }

    public record Settings(int occupancyWarningPercent, int allocationStopPercent) {
        public int entryDelaySeconds(int capacity, int parked, int arriving) {
            if (capacity == 0) {
                return 0;
            }
            double load = 100.0 * (parked + arriving) / capacity;
            double aboveWarning = Math.max(0, load - occupancyWarningPercent) / (100 - occupancyWarningPercent);
            return (int) Math.round(240 * aboveWarning + 180.0 * arriving / capacity);
        }

        public Settings {
            if (occupancyWarningPercent < 1 || occupancyWarningPercent >= allocationStopPercent
                    || allocationStopPercent > 100) {
                throw new IllegalArgumentException(
                        "Occupancy thresholds must satisfy 1 <= warning < stop <= 100");
            }
        }
    }
}
