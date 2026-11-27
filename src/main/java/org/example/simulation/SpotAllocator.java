package org.example.simulation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingLane;
import org.example.model.ParkingSpot;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;

final class SpotAllocator {
    private static final long LONG_STAY_SECONDS = 3 * 86_400L;

    private final AirportConfiguration airport;
    private final Map<String, List<ParkingLane>> lanesByZone = new HashMap<>();

    SpotAllocator(AirportConfiguration airport) {
        this.airport = airport;
        for (ParkingLane lane : airport.lanes().values()) {
            lanesByZone.computeIfAbsent(lane.zoneId(), id -> new ArrayList<>()).add(lane);
        }
    }

    Recommendation recommend(ArrivalSimulator.Request request, long time, Map<String, SpotStatus> states) {
        Recommendation best = null;
        boolean urgent = request.flight().departure() && request.flight().scheduledAt() - time <= 3_600;

        for (var zone : airport.zones().values()) {
            List<ParkingLane> lanes = lanesByZone.getOrDefault(zone.zoneId(), List.of());
            int[] traffic = new int[lanes.size()];
            int occupied = 0;
            for (int index = 0; index < lanes.size(); index++) {
                for (String spotId : lanes.get(index).spotIds()) {
                    SpotStatus state = states.get(spotId);
                    if (state == SpotStatus.PENDING || state == SpotStatus.OCCUPIED) {
                        occupied++;
                        traffic[index] += state == SpotStatus.PENDING ? 2 : 1;
                    }
                }
            }
            if (100L * occupied >= (long) zone.spotIds().size() * airport.settings().allocationStopPercent()) {
                continue;
            }
            for (int index = 0; index < lanes.size(); index++) {
                ParkingLane lane = lanes.get(index);
                int first = Math.max(0, index - 1);
                int last = Math.min(lanes.size() - 1, index + 1);
                int nearbyTraffic = 0;
                int nearbyCapacity = 0;
                for (int neighbour = first; neighbour <= last; neighbour++) {
                    nearbyTraffic += traffic[neighbour];
                    nearbyCapacity += lanes.get(neighbour).spotIds().size();
                }
                double lessCongested = 1.0 - nearbyTraffic / (2.0 * nearbyCapacity);
                for (String spotId : lane.spotIds()) {
                    ParkingSpot spot = airport.spots().get(spotId);
                    if (states.get(spotId) != SpotStatus.AVAILABLE || !eligible(request, spot)) {
                        continue;
                    }
                    var distance = airport.walkingDistanceMeters(spotId, request.flight().terminalId());
                    if (distance.isEmpty()) {
                        continue;
                    }
                    double proximity = 1.0 / (1 + distance.getAsInt() / 300.0);
                    double fit = spacePreference(request, spot);
                    double score = urgent ? 0.65 * proximity + 0.25 * lessCongested + 0.10 * fit
                            : 0.55 * proximity + 0.30 * lessCongested + 0.15 * fit;
                    if (best == null || score > best.score()
                            || (score == best.score() && spotId.compareTo(best.spotId()) < 0)) {
                        best = new Recommendation(spotId, score);
                    }
                }
            }
        }
        return best;
    }

    private static boolean eligible(ArrivalSimulator.Request request, ParkingSpot spot) {
        Dimensions bay = spot.dimensions();
        Dimensions vehicle = request.size();
        if (spot.vehicleType() != request.driver().vehicleType() || bay == null
                || vehicle.widthCm() > bay.widthCm() || vehicle.lengthCm() > bay.lengthCm()
                || vehicle.maxHeightCm() > bay.maxHeightCm()
                || (request.charging() && !spot.chargingAvailable())
                || (request.accessible() && !spot.accessible())) {
            return false;
        }
        return switch (spot.spotType()) {
            case AIRPORT_EMPLOYEE_RESERVED ->
                request.subscriptionValid() && request.driver().category() == UserType.AIRPORT_EMPLOYEE;
            case AIRLINE_STAFF_RESERVED ->
                request.subscriptionValid() && request.driver().category() == UserType.AIRLINE_STAFF;
            case COMMERCIAL -> request.driver().vehicleType() == VehicleType.COMMERCIAL;
            case GENERAL, LONG_TERM -> true;
        };
    }

    private static double spacePreference(ArrivalSimulator.Request request, ParkingSpot spot) {
        double fit = switch (spot.spotType()) {
            case AIRPORT_EMPLOYEE_RESERVED, AIRLINE_STAFF_RESERVED, COMMERCIAL -> 1;
            case LONG_TERM -> request.expectedSeconds() > LONG_STAY_SECONDS ? 1 : 0.2;
            case GENERAL -> 0.6;
        };
        if (spot.accessible() && !request.accessible()) {
            fit -= 0.35;
        }
        if (spot.chargingAvailable() && !request.charging()) {
            fit -= 0.20;
        }
        return Math.max(0, fit);
    }

    record Recommendation(String spotId, double score) {
    }
}
