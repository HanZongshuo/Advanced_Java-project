/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

//Vehicle identification and the category used to match parking spaces.
public record Vehicle(String licensePlate, VehicleType vehicleType) {
    public enum VehicleType {
        CAR,
        MOTORCYCLE,
        COMMERCIAL
    }
}
