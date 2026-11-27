package org.example.model;

import java.util.List;

/** A lane within a parking zone, with its spaces in layout order. */
public record ParkingLane(String laneId, String zoneId, List<String> spotIds) {
    public ParkingLane {
        spotIds = List.copyOf(spotIds);
    }
}
