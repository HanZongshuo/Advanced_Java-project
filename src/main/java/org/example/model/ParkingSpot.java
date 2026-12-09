/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

/** A single parking space with its allocation category, features, and current state. */
public record ParkingSpot(
        String spotId,
        SpotType spotType,
        Vehicle.VehicleType vehicleType,
        boolean accessible,
        boolean chargingAvailable,
        SpotStatus status,
        Dimensions dimensions,
        Position position
) {
    /** Creates a spot from a layout that omits physical details. */
    public ParkingSpot(String spotId, SpotType spotType, Vehicle.VehicleType vehicleType,
            boolean accessible, boolean chargingAvailable, SpotStatus status) {
        this(spotId, spotType, vehicleType, accessible, chargingAvailable, status, null, null);
    }

    /** Bay width, bay length and vehicle height limit, all in centimeters. */
    public record Dimensions(int widthCm, int lengthCm, int maxHeightCm) {
    }

    /** Bay center in zone-local centimeters. */
    public record Position(int xCm, int yCm) {
    }

    public enum SpotType {
        GENERAL,
        AIRPORT_EMPLOYEE_RESERVED,
        AIRLINE_STAFF_RESERVED,
        COMMERCIAL,
        LONG_TERM
    }

    public enum SpotStatus {
        AVAILABLE,
        PENDING,
        BOOKED,
        OCCUPIED,
        UNAUTHORIZED,
        OVERTIME,
        UNAVAILABLE
    }
}
