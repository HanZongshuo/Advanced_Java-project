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
