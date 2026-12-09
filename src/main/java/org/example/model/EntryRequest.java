/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

import java.time.Duration;
import java.util.Objects;

/**
 * Information collected at entry. Destination fields and subscription number
 * may be null. A null expected stay represents the default under-24-hour category.
 */
public record EntryRequest(
        Vehicle vehicle,
        String departureFlightNumber,
        String arrivalFlightNumber,
        String terminalId,
        String airlineCode,
        String subscriptionNumber,
        Duration expectedStay,
        boolean chargingRequired,
        boolean accessibleSpotRequired
) {
    public EntryRequest {
        Objects.requireNonNull(vehicle, "Vehicle is required");
        if (isMissing(departureFlightNumber) && isMissing(arrivalFlightNumber)
                && isMissing(terminalId) && isMissing(airlineCode)) {
            throw new IllegalArgumentException("At least one destination is required");
        }
        if (expectedStay != null && (expectedStay.isZero() || expectedStay.isNegative())) {
            throw new IllegalArgumentException("Expected stay must be positive");
        }
    }

    private static boolean isMissing(String value) {
        return value == null || value.isBlank();
    }
}
