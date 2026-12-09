/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

public class SimulatedParkingSpotDevice implements ParkingSpotDevice {

    @Override
    public Observation detectArrival(String spotId, String plate) {
        return new Observation(spotId, plate, true);
    }
    @Override
    public Observation detectDeparture(String spotId, String plate) {
        return new Observation(spotId, plate, false);
    }
}
