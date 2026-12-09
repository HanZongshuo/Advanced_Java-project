/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

import java.util.List;

//A lane within a parking zone, with its spaces in layout order.
public record ParkingLane(String laneId, String zoneId, List<String> spotIds) {
    public ParkingLane {
        spotIds = List.copyOf(spotIds);
    }
}
