package org.example.config;

import static org.example.model.ParkingSpot.SpotType.AIRLINE_STAFF_RESERVED;
import static org.example.model.ParkingSpot.SpotType.AIRPORT_EMPLOYEE_RESERVED;
import static org.example.model.ParkingSpot.SpotType.COMMERCIAL;
import static org.example.model.ParkingSpot.SpotType.GENERAL;
import static org.example.model.ParkingSpot.SpotType.LONG_TERM;
import static org.example.model.Vehicle.VehicleType.CAR;
import static org.example.model.Vehicle.VehicleType.MOTORCYCLE;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingLane;
import org.example.model.ParkingSpot;
import org.example.model.ParkingZone;
import org.example.model.Terminal;
import org.example.model.Vehicle.VehicleType;

/** Builds the initial parking layout from capacities using fixed allocation and distance rules. */
public final class AirportLayoutGenerator {
    private static final int TERMINAL_SPACING_METERS = 300;
    private static final int TERMINAL_ACCESS_METERS = 80;
    private static final int SPOT_SPACING_CM = 400;
    private static final int LANE_SPACING_CM = 1_400;

    private record SpotShare(int percent, ParkingSpot.SpotType category, VehicleType vehicle,
            boolean accessible, boolean charging) {
    }

    private static final List<SpotShare> DISTRIBUTION = List.of(
            new SpotShare(1, GENERAL, CAR, true, true),
            new SpotShare(6, GENERAL, CAR, false, true),
            new SpotShare(58, GENERAL, CAR, false, false),
            new SpotShare(5, GENERAL, MOTORCYCLE, false, false),
            new SpotShare(1, AIRPORT_EMPLOYEE_RESERVED, CAR, true, false),
            new SpotShare(1, AIRPORT_EMPLOYEE_RESERVED, CAR, false, true),
            new SpotShare(8, AIRPORT_EMPLOYEE_RESERVED, CAR, false, false),
            new SpotShare(1, AIRLINE_STAFF_RESERVED, CAR, false, true),
            new SpotShare(4, AIRLINE_STAFF_RESERVED, CAR, false, false),
            new SpotShare(5, COMMERCIAL, VehicleType.COMMERCIAL, false, false),
            new SpotShare(1, LONG_TERM, CAR, false, true),
            new SpotShare(9, LONG_TERM, CAR, false, false));

    private static final List<SpotShare> PERCENTILES = DISTRIBUTION.stream()
            .flatMap(share -> Collections.nCopies(share.percent(), share).stream()).toList();

    public AirportConfiguration generate(AirportOverview overview) {
        List<AirportOverview.Zone> zonePlans = overview.zones().stream()
                .sorted(Comparator.comparing(AirportOverview.Zone::zoneId)).toList();
        Map<String, Terminal> terminals = new HashMap<>();
        List<String> terminalIds = new ArrayList<>();
        for (int index = 0; index < overview.terminalCount(); index++) {
            String id = "T" + (index + 1);
            terminals.put(id, new Terminal(id, "Terminal " + (index + 1)));
            terminalIds.add(id);
        }

        Map<String, ParkingZone> zones = new HashMap<>();
        Map<String, ParkingLane> lanes = new HashMap<>();
        Map<String, ParkingSpot> spots = new HashMap<>();
        Map<String, Map<String, Integer>> distances = new HashMap<>();

        long terminalSpan = (long) (terminalIds.size() - 1) * TERMINAL_SPACING_METERS;
        for (int zoneIndex = 0; zoneIndex < zonePlans.size(); zoneIndex++) {
            AirportOverview.Zone plan = zonePlans.get(zoneIndex);
            String zoneId = plan.zoneId();
            int copiesPerPercent = copiesPerPercent(plan);
            long zoneAnchor = terminalSpan * zoneIndex / Math.max(1, zonePlans.size() - 1);
            int nearestTerminal = (int) ((zoneAnchor + (TERMINAL_SPACING_METERS - 1) / 2)
                    / TERMINAL_SPACING_METERS);
            List<String> zoneSpots = new ArrayList<>();
            String lanePattern = zoneId + "-L%0" + numberWidth(plan.laneCount()) + "d";
            String spotNumberPattern = "%0" + numberWidth(plan.spotsPerLane()) + "d";

            for (int laneIndex = 0; laneIndex < plan.laneCount(); laneIndex++) {
                String laneId = String.format(Locale.ROOT, lanePattern, laneIndex + 1);
                List<String> laneSpots = new ArrayList<>();
                int yCm = coordinate(laneIndex, LANE_SPACING_CM);
                for (int spotIndex = 0; spotIndex < plan.spotsPerLane(); spotIndex++) {
                    String spotId = laneId + "-" + String.format(Locale.ROOT, spotNumberPattern, spotIndex + 1);
                    int zonePosition = laneIndex * plan.spotsPerLane() + spotIndex;
                    SpotShare share = PERCENTILES.get(zonePosition / copiesPerPercent);
                    int xCm = coordinate(spotIndex, SPOT_SPACING_CM);
                    spots.put(spotId, createSpot(spotId, share, xCm, yCm));
                    distances.put(spotId, walkingDistances(terminalIds, zoneAnchor, xCm, yCm));
                    laneSpots.add(spotId);
                }
                lanes.put(laneId, new ParkingLane(laneId, zoneId, laneSpots));
                zoneSpots.addAll(laneSpots);
            }
            zones.put(zoneId, new ParkingZone(zoneId, "Zone " + zoneId, zoneSpots,
                    Set.of(terminalIds.get(nearestTerminal))));
        }

        AirportConfiguration.Settings settings = new AirportConfiguration.Settings(80, 90);
        return new AirportConfiguration(overview.airportId(), overview.name(), settings, terminals,
                zones, lanes, spots, distances);
    }

    private static int copiesPerPercent(AirportOverview.Zone zone) {
        long capacity = (long) zone.laneCount() * zone.spotsPerLane();
        if (capacity <= 0 || capacity > Integer.MAX_VALUE || capacity % 100 != 0) {
            throw new IllegalArgumentException("Zone " + zone.zoneId()
                    + " capacity must be a positive multiple of 100 to preserve the exact parking ratios");
        }
        return (int) (capacity / 100);
    }

    private static int numberWidth(int count) {
        return Math.max(2, Integer.toString(count).length());
    }

    private static int coordinate(int index, int spacing) {
        return layoutValue((long) index * spacing + spacing / 2);
    }

    private static ParkingSpot createSpot(String spotId, SpotShare share, int xCm, int yCm) {
        ParkingSpot.Dimensions dimensions = switch (share.vehicle()) {
            case MOTORCYCLE -> new ParkingSpot.Dimensions(140, 260, 220);
            case COMMERCIAL -> new ParkingSpot.Dimensions(340, 750, 380);
            case CAR -> share.accessible() ? new ParkingSpot.Dimensions(360, 550, 230)
                    : new ParkingSpot.Dimensions(260, 530, 230);
        };
        return new ParkingSpot(spotId, share.category(), share.vehicle(), share.accessible(),
                share.charging(), ParkingSpot.SpotStatus.AVAILABLE, dimensions, new ParkingSpot.Position(xCm, yCm));
    }

    private static Map<String, Integer> walkingDistances(List<String> terminalIds, long zoneAnchor, int xCm, int yCm) {
        Map<String, Integer> distances = new HashMap<>();
        int localWalkMeters = xCm / 100 + yCm / 100;
        for (int index = 0; index < terminalIds.size(); index++) {
            long terminalAnchor = (long) index * TERMINAL_SPACING_METERS;
            long distance = TERMINAL_ACCESS_METERS + Math.abs(zoneAnchor - terminalAnchor) + localWalkMeters;
            distances.put(terminalIds.get(index), layoutValue(distance));
        }
        return distances;
    }

    private static int layoutValue(long value) {
        if (value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Airport dimensions exceed the supported range");
        }
        return (int) value;
    }
}
