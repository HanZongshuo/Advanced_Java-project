package org.example.config;

import java.util.List;

/** The airport capacities supplied by the XML file. */
public record AirportOverview(String airportId, String name, int terminalCount, List<Zone> zones) {
    public AirportOverview {
        zones = List.copyOf(zones);
    }

    public record Zone(String zoneId, int laneCount, int spotsPerLane) {
    }
}
