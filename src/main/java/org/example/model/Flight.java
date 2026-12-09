/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

import java.time.Instant;

//A single arrival or departure at the specified airport and schedule time.
public record Flight(String airportId, String flightNumber, String airlineCode, String airlineName,
        String terminalId, String originCode, String destinationCode, Direction direction, Instant scheduledAt) {
    public enum Direction {
        ARRIVAL,
        DEPARTURE
    }
}
