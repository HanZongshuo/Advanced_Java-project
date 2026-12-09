/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.config;

import java.util.List;
public record AirportOverview(String airportId, String name, int terminalCount, List<Zone> zones) {
    public AirportOverview {
        zones = List.copyOf(zones);
    }

    public record Zone(String zoneId, int laneCount, int spotsPerLane) {
    }
}
