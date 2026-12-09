/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

public interface ParkingSpotDevice {
    record Observation(String spotId, String plate, boolean occupied) { }
    Observation detectArrival(String spotId, String plate);
    Observation detectDeparture(String spotId, String plate);
}
