package org.example.device;

public interface ParkingSpotDevice {

    record Observation(String spotId, String plate, boolean occupied) {
    }

    Observation detectArrival(String spotId, String plate);

    Observation detectDeparture(String spotId, String plate);
}
