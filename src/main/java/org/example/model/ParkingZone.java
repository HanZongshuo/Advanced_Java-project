package org.example.model;

import java.util.List;
import java.util.Set;

/** A named parking area, its parking spaces and the terminals it serves. */
public record ParkingZone(String zoneId, String name, List<String> spotIds, Set<String> terminalIds) {
    public ParkingZone {
        spotIds = List.copyOf(spotIds);
        terminalIds = Set.copyOf(terminalIds);
    }

    public ParkingZone(String zoneId, String name, List<String> spotIds) {
        this(zoneId, name, spotIds, Set.of());
    }
}
