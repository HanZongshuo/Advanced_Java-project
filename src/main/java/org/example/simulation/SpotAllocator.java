/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final Map<String, String> lanesBySpot = new HashMap<>();
    private final Map<String, List<ParkingLane>> lanesByZone = new HashMap<>();

    SpotAllocator(AirportConfiguration airport) {
        this.airport = airport;
        for (ParkingLane lane : airport.lanes().values()) {
            lane.spotIds().forEach(spot -> lanesBySpot.put(spot, lane.laneId()));
            lanesByZone.computeIfAbsent(lane.zoneId(), id -> new ArrayList<>()).add(lane);
        }
    }

    Recommendation recommend(ArrivalSimulator.Request request, long time, Map<String, SpotStatus> states,
            String bookedSpot, Set<String> closedLanes) {
        return recommend(request,time,states,bookedSpot,closedLanes,true);
    }

    Recommendation recommend(ArrivalSimulator.Request request, long time, Map<String, SpotStatus> states,
            String bookedSpot, Set<String> closedLanes,boolean accessibleAuthorized) {
        if (isClosed(bookedSpot, closedLanes)) bookedSpot = null;
        Recommendation best = null;
        boolean urgent = request.flight().departure() && request.flight().scheduledAt() - time <= 3_600;

        for (var zone : airport.zones().values()) {
            List<ParkingLane> lanes = lanesByZone.getOrDefault(zone.zoneId(), List.of());
            int[] traffic = new int[lanes.size()];
            int parked = 0;
            int arriving = 0;
            int held = 0;
            for (int index = 0; index < lanes.size(); index++) {
                for (String spotId : lanes.get(index).spotIds()) {
                    SpotStatus state = states.get(spotId);
                    if (state == SpotStatus.PENDING) {
                        arriving++;
                        traffic[index] += 2;
                    } else if (state == SpotStatus.OCCUPIED || state == SpotStatus.UNAUTHORIZED
                            || state == SpotStatus.OVERTIME) {
                        parked++;
                        traffic[index]++;
                    } else if (state == SpotStatus.BOOKED) {
                        held++;
                    }
                }
            }
            int capacity = zone.spotIds().size();
            if (capacity == 0) {
                continue;
            }
            double occupancyRate = (parked + arriving + held)
                    / (double) capacity;
            if (100L * (parked + arriving + held) >= (long) capacity * airport.settings().allocationStopPercent()
                    || (bookedSpot != null && !zone.spotIds().contains(bookedSpot))) {
                continue;
            }
            int trafficDelay = airport.settings().entryDelaySeconds(capacity, parked, arriving);
            for (int index = 0; index < lanes.size(); index++) {
                ParkingLane lane = lanes.get(index);
                if (closedLanes.contains(lane.laneId())) continue;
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
                    if (states.get(spotId) != SpotStatus.AVAILABLE || !eligible(request, spot) || (spot.accessible() && !accessibleAuthorized)
                            || (bookedSpot != null && !bookedSpot.equals(spotId))) {
                        continue;
                    }
                    var distance = airport.walkingDistanceMeters(spotId, request.flight().terminalId());
                    if (distance.isEmpty()) {
                        continue;
                    }
                    double proximity = 1.0 / (1 + distance.getAsInt() / 300.0);
                    double distancePreference = urgent
                            ? proximity
                            : (1 - occupancyRate) * proximity
                            + occupancyRate * (1 - proximity);
                    double fit = spacePreference(request, spot);
                    double score = urgent
                            ? 0.65 * distancePreference
                            + 0.25 * lessCongested
                            + 0.10 * fit
                            : 0.55 * distancePreference
                            + 0.30 * lessCongested
                            + 0.15 * fit;

                    score -= trafficDelay / 1200.0;
                    if (best == null || score > best.score()
                            || (score == best.score() && spotId.compareTo(best.spotId()) < 0)) {
                        best = new Recommendation(spotId, score, trafficDelay);
                    }
                }
            }
        }
        // If the reserved bay cannot be used, try other eligible zones.
        if (best == null && bookedSpot != null) {
            return recommend(request, time, states, null, closedLanes, accessibleAuthorized);
        }
        return best;
    }

    boolean isClosed(String spot, Set<String> closedLanes) {
        String lane = lanesBySpot.get(spot);
        return lane != null && closedLanes.contains(lane);
    }

    private static boolean eligible(ArrivalSimulator.Request request, ParkingSpot spot) {
        if (request.expectedSeconds() > LONG_STAY_SECONDS
                && spot.spotType() != ParkingSpot.SpotType.LONG_TERM) {
            return false;
        }

        Dimensions bay = spot.dimensions();
        Dimensions vehicle = request.size();
        VehicleType vehicleType = request.vehicleType();
        if (spot.vehicleType() != vehicleType || bay == null
                || (vehicleType == VehicleType.COMMERCIAL && spot.spotType() != ParkingSpot.SpotType.COMMERCIAL)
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
            case COMMERCIAL -> vehicleType == VehicleType.COMMERCIAL;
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

    record Recommendation(String spotId, double score, int trafficDelay) {
    }
}
