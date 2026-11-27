package org.example.model;

import java.time.Instant;

/**
 * One parking visit. The user ID is optional, and each timestamp after entry is
 * null until its corresponding event occurs. Billing uses parkedAt and leftSpotAt.
 */
public record ParkingSession(
        String sessionId,
        String userId,
        String licensePlate,
        String assignedSpotId,
        Instant enteredAt,
        Instant parkedAt,
        Instant leftSpotAt,
        Instant exitedAt
) {
}
