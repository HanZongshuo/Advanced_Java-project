/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import org.example.application.SpotAllocator;

import org.example.model.AllocationRequest;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.Vehicle.VehicleType;

public final class GateForecast {
    private static final int VEHICLE_LIMIT = 8;
    private static final int ACTIVE_LOOKBACK_SECONDS = 3_600;
    private final AirportConfiguration airport;
    private final Map<String, String> spotZones;
    private long cachedRun;
    private ArrivalSimulator arrivals;

    public GateForecast(AirportConfiguration airport) {
        this.airport = airport;
        var zones = new HashMap<String, String>();
        airport.zones().values().forEach(zone -> zone.spotIds().forEach(spot -> zones.put(spot, zone.zoneId())));
        spotZones = Map.copyOf(zones);
    }

    public Snapshot read(Connection connection, int minutes) throws SQLException {
        long runId, clock, seed;
        try (var query = connection.prepareStatement("""
                SELECT run_id, virtual_at, seed FROM parking_simulation.sim_run
                WHERE layout_database = DATABASE() AND airport_id = ? ORDER BY run_id DESC LIMIT 1
                """)) {
            query.setString(1, airport.airportId());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    return Snapshot.EMPTY;
                }
                runId = rows.getLong(1);
                clock = rows.getLong(2);
                seed = rows.getLong(3);
            }
        } catch (SQLException error) {
            if ("42S02".equals(error.getSQLState())) {
                return Snapshot.EMPTY;
            }
            throw error;
        }
        long until = clock + 60L * minutes;
        var journeys = new ArrayList<>(readActive(connection, runId, clock));
        List<ArrivalPlan.Slot> queue;
        try {
            queue = ArrivalPlan.upcoming(connection, runId, until, VEHICLE_LIMIT);
        } catch (SQLException error) {
            if ("42S02".equals(error.getSQLState())) return snapshot(clock, journeys);
            throw error;
        }
        if (queue.isEmpty()) {
            return snapshot(clock, journeys);
        }
        ScenarioSettings settings;
        try {
            settings = ScenarioStore.frozen(connection, airport, runId);
        } catch (IOException error) {
            throw new SQLException("Could not read the scenario for the Gate forecast", error);
        }
        if (settings == null) settings = ScenarioSettings.defaults(airport);
        if (cachedRun != runId) {
            arrivals = new ArrivalSimulator(connection, runId, airport, settings);
            cachedRun = runId;
        }
        var holds = readHolds(connection, runId, clock);
        var bookings = new HashMap<Long, Reservations.Hold>();
        var bookedPlates = new HashSet<String>();
        holds.values().forEach(hold -> {
            bookings.put(-hold.id(), hold);
            bookedPlates.add(hold.plate());
        });
        var states = new HashMap<String, SpotStatus>();
        try (var query = connection.createStatement();
                var rows = query.executeQuery("SELECT spot_id, status FROM mia_parking_spot")) {
            while (rows.next()) {
                states.put(rows.getString(1), SpotStatus.valueOf(rows.getString(2)));
            }
        }
        double currentOccupancy = SimulationRunner.travelOccupancy(connection);
        holds.keySet().forEach(spot -> states.replace(spot, SpotStatus.AVAILABLE, SpotStatus.BOOKED));
        var allocator = new SpotAllocator(airport);
        var closures = LaneClosures.active(connection, runId, clock);
        Projection adjusted = new Projection(states, new HashSet<>());
        Projection original = closures.isEmpty() ? adjusted : new Projection(new HashMap<>(states), new HashSet<>());
        for (var approach : queue) {
            var hold = bookings.get(approach.number());
            if (approach.number() < 0 && hold == null) {
                continue;
            }
            boolean booked = hold != null;
            String bookedSpot = booked ? hold.spotId() : null;
            if (booked) {
                adjusted.states().replace(bookedSpot, SpotStatus.BOOKED, SpotStatus.AVAILABLE);
                original.states().replace(bookedSpot, SpotStatus.BOOKED, SpotStatus.AVAILABLE);
                bookedPlates.remove(hold.plate());
            }
            long estimate = Math.max(clock, approach.at());
            var planned = ArrivalPlan.read(connection, arrivals, runId, approach.number(), estimate);
            if (planned == null) continue;
            var reading = ArrivalSimulator.plannedReading(approach.number(), planned.request());
            AllocationRequest request;
            try {
                request = new org.example.application.EntryRequestResolver(airport, org.example.persistence.JdbcParkingStore::new).resolve(connection, runId, estimate, reading, planned.request());
            } catch (IllegalArgumentException invalidInput) {
                continue;
            }
            String plate = request.driver().plate();
            boolean eligible = (booked || !bookedPlates.contains(plate))
                    && org.example.application.ParkingEntryService.rejectionReason(new org.example.persistence.JdbcParkingStore(connection), runId, request) == null;
            var closed = LaneClosures.closedAt(closures, estimate);
            boolean accessibleAuthorized=org.example.security.AccessibilityService.authorized(connection,runId,request.driver().id(),plate,estimate);
            var suggested = project(adjusted, allocator, request, estimate, bookedSpot, eligible, closed,accessibleAuthorized);
            var baseline = original == adjusted ? suggested
                    : project(original, allocator, request, estimate, bookedSpot, eligible, Set.of(),accessibleAuthorized);
            String bay = suggested == null ? null : suggested.spotId();
            String previousBay = baseline == null ? null : baseline.spotId();
            Bay previous = previousBay != null && !Objects.equals(previousBay, bay)
                    ? new Bay(spotZones.get(previousBay), previousBay) : null;
            if (bay == null && previous == null && booked && adjusted.states().get(bookedSpot) != SpotStatus.UNAVAILABLE
                    && !allocator.isClosed(bookedSpot, closed)) bay = bookedSpot;
            String zone = bay == null ? null : spotZones.get(bay);
            String terminal = request.flight().terminalId();
            Status status = suggested == null ? Status.RECHECK : previous != null ? Status.REROUTED
                    : booked ? Status.BOOKED : Status.PREVIEW;
            Long atBay = null;
            if (suggested != null) {
                double distance = airport.walkingDistanceMeters(suggested.spotId(), terminal).orElse(300);
                double occupancy = currentOccupancy + adjusted.plates().size() / (double) states.size();
                atBay = estimate + SimulationRunner.entryTravelSeconds(distance, occupancy, settings,
                        seed, approach.number());
            }
            var flight = request.flight();
            Walk walk = atBay == null ? null : estimateWalk(approach.number(), bay, terminal, atBay);
            journeys.add(new Journey(approach.number(), approach.at(), plate, request.driver().id(),
                    reading.gateId(), zone, bay,
                    terminal, new FlightDetails(flight.number(), flight.departure(), flight.scheduledAt(),
                            flight.airline(), flight.remoteAirport()), atBay, status, previous,
                    request.vehicleType(), request.size(), walk));
        }
        return snapshot(clock, journeys);
    }

    private static String gate(long arrivalNumber) {
        return Math.floorMod(arrivalNumber, 2) == 0 ? "G2" : "G1";
    }

    private static SpotAllocator.Recommendation project(Projection projection, SpotAllocator allocator,
            AllocationRequest request, long at, String bookedSpot, boolean eligible, Set<String> closed,boolean accessibleAuthorized) {
        String plate = request.driver().plate();
        if (!eligible || projection.plates().contains(plate)) return null;
        if (bookedSpot != null && projection.states().get(bookedSpot) == SpotStatus.UNAVAILABLE) bookedSpot = null;
        var suggestion = allocator.recommend(request, at, projection.states(), bookedSpot, closed,accessibleAuthorized);
        if (suggestion != null) {
            projection.states().put(suggestion.spotId(), SpotStatus.PENDING);
            projection.plates().add(plate);
        }
        return suggestion;
    }

    private record Projection(Map<String, SpotStatus> states, Set<String> plates) { }

    private static Map<String, Reservations.Hold> readHolds(Connection connection, long runId, long clock)
            throws SQLException {
        try {
            return Reservations.active(connection, runId, clock);
        } catch (SQLException error) {
            if ("42S02".equals(error.getSQLState())) {
                return Map.of();
            }
            throw error;
        }
    }

    private List<Journey> readActive(Connection connection, long runId, long clock)
            throws SQLException {
        var active = new ArrayList<Journey>();
        try (var query = connection.prepareStatement("""
                WITH active_journeys AS (
                    SELECT s.arrival_number, s.arrived_at, s.plate, s.user_id, s.vehicle_type, s.width_cm, s.length_cm,
                           s.height_cm, s.state, s.spot_id, s.terminal_id, g.gate_id,
                           IF(g.session_id IS NULL OR g.departure_flight IS NOT NULL OR g.arrival_flight IS NOT NULL,
                               f.flight_number, NULL) AS flight_number, f.direction, f.scheduled_at,
                           IF(g.destination_terminal IS NULL, f.airline_code, NULL) AS airline_code, f.remote_airport_code,
                           COALESCE(s.parked_at, (
                               SELECT MIN(e.executes_at) FROM parking_simulation.sim_event e
                               WHERE e.run_id = s.run_id AND e.reference_number = s.arrival_number
                                 AND e.event_type IN ('PARK', 'RELOCATE') AND NOT e.processed
                           )) AS at_bay
                    FROM parking_simulation.sim_session s
                    JOIN parking_simulation.sim_flight f ON f.flight_id = s.flight_id
                    LEFT JOIN parking_simulation.sim_entry_gate g ON g.session_id=s.session_id
                    WHERE s.run_id = ? AND s.state IN ('PENDING', 'PARKED')
                )
                SELECT * FROM active_journeys
                WHERE at_bay IS NOT NULL AND (state = 'PENDING' OR at_bay BETWEEN ? AND ?)
                """)) {
            query.setLong(1, runId);
            query.setLong(2, clock - ACTIVE_LOOKBACK_SECONDS);
            query.setLong(3, clock);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    long number = rows.getLong("arrival_number");
                    long atBay = rows.getLong("at_bay");
                    String bay = rows.getString("spot_id");
                    String terminal = rows.getString("terminal_id");
                    Walk walk = estimateWalk(number, bay, terminal, atBay);
                    boolean parked = rows.getString("state").equals("PARKED");
                    if (parked && (walk == null || walk.at() <= clock)) {
                        continue;
                    }
                    active.add(new Journey(number, rows.getLong("arrived_at"), rows.getString("plate"),
                            rows.getString("user_id"), Objects.toString(rows.getString("gate_id"), gate(number)),
                            spotZones.get(bay), bay, terminal,
                            new FlightDetails(rows.getString("flight_number"), rows.getString("direction").equals("DEPARTURE"),
                                    rows.getLong("scheduled_at"), rows.getString("airline_code"), rows.getString("remote_airport_code")),
                            atBay,
                            parked ? Status.WALKING : Status.DRIVING, null,
                            VehicleType.valueOf(rows.getString("vehicle_type")),
                            new Dimensions(rows.getInt("width_cm"), rows.getInt("length_cm"), rows.getInt("height_cm")),
                            walk));
                }
            }
        }
        return active;
    }

    private Walk estimateWalk(long number, String bay, String terminal, long atBay) {
        if (bay == null) {
            return null;
        }
        var distance = airport.walkingDistanceMeters(bay, terminal);
        if (distance.isEmpty()) {
            return null;
        }
        long at = atBay + 40 + Math.round(distance.getAsInt() / 1.3);
        int people = 1 + Math.floorMod(Long.hashCode(number * 0x9E3779B97F4A7C15L), 4);
        return new Walk(at, people, distance.getAsInt());
    }

    private static Comparator<Journey> journeyOrder() {
        return Comparator.comparingLong(Journey::nextAt).thenComparingLong(Journey::number);
    }

    private static Snapshot snapshot(long clock, List<Journey> journeys) {
        return new Snapshot(clock, journeys.stream().sorted(journeyOrder()).toList());
    }

    public record Snapshot(Long clock, List<Journey> journeys) {
        public static final Snapshot EMPTY = new Snapshot(null, List.of());
    }

    public enum Status {
        PREVIEW("Expected"), BOOKED("Booked"), REROUTED("Rerouted"), RECHECK("Recheck at entry"),
        DRIVING("Driving to bay"), WALKING("Walking forecast");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record Journey(long number, long at, String plate, String userId, String gate, String zone, String bay, String terminal,
            FlightDetails flight, Long atBay, Status status, Bay previous,
            VehicleType vehicleType, Dimensions size, Walk walk) {
        public long nextAt() {
            return switch (status) {
                case DRIVING -> atBay;
                case WALKING -> walk.at();
                default -> at;
            };
        }
    }

    public record FlightDetails(String number, boolean departure, long scheduledAt, String airline, String remoteAirport) { }

    public record Bay(String zone, String id) { }

    public record Walk(long at, int people, int distance) { }
}
