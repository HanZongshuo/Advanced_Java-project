package org.example.model;

/** Vehicle identification and the category used to match parking spaces. */
public record Vehicle(String licensePlate, VehicleType vehicleType) {
    public enum VehicleType {
        CAR,
        MOTORCYCLE,
        COMMERCIAL
    }
}
