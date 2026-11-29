package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingSpot.SpotStatus;

/** Read-only projection of the real arrival schedule, using the current allocation rules and space snapshot. */
public final class GateForecast {
    private static final int VEHICLE_LIMIT = 8;
    private static final int WALK_LIMIT = 12;
    private static final int WALK_LOOKBACK_SECONDS = 3_600;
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
        long runId, clock, end, seed;
        try (var query = connection.prepareStatement("""
                SELECT run_id, virtual_at, arrival_end_at, seed FROM parking_simulation.sim_run
                WHERE layout_database = DATABASE() AND airport_id = ?
                """)) {
            query.setString(1, airport.airportId());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    return Snapshot.EMPTY;
                }
                runId = rows.getLong(1);
                clock = rows.getLong(2);
                end = rows.getLong(3);
                seed = rows.getLong(4);
            }
        } catch (SQLException error) {
            if ("42S02".equals(error.getSQLState())) {
                return Snapshot.EMPTY;
            }
            throw error;
        }
        long until = clock + 60L * minutes;
        var queue = new PriorityQueue<Approach>(Comparator.comparingLong(Approach::at).thenComparingLong(Approach::number));
        try (var query = connection.prepareStatement("""
                SELECT executes_at, reference_number FROM parking_simulation.sim_event
                WHERE run_id = ? AND NOT processed AND event_type = 'ARRIVAL' AND executes_at BETWEEN ? AND ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, clock);
            query.setLong(3, until);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    queue.add(new Approach(rows.getLong(1), rows.getLong(2)));
                }
            }
        }
        var walks = new ArrayList<Walk>();
        readWalking(connection, runId, clock, until, walks);
        if (queue.isEmpty()) {
            return snapshot(clock, List.of(), walks);
        }
        if (cachedRun != runId) {
            arrivals = new ArrivalSimulator(connection, runId);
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
        holds.keySet().forEach(spot -> states.replace(spot, SpotStatus.AVAILABLE, SpotStatus.BOOKED));
        var allocator = new SpotAllocator(airport);
        var vehicles = new ArrayList<Vehicle>();
        var projectedPlates = new HashSet<String>();
        int ordinary = 0;
        while (!queue.isEmpty()) {
            var approach = queue.remove();
            var hold = bookings.get(approach.number());
            if (approach.number() < 0 && hold == null) {
                continue;
            }
            boolean booked = hold != null;
            String bookedSpot = booked ? hold.spotId() : null;
            if (booked) {
                states.replace(bookedSpot, SpotStatus.BOOKED, SpotStatus.AVAILABLE);
                bookedPlates.remove(hold.plate());
            }
            var request = arrivals.generate(connection, runId, seed, approach.number(), approach.at(),
                    booked ? hold.plate() : null);
            String plate = request.driver().plate();
            boolean eligible = !projectedPlates.contains(plate) && (booked || !bookedPlates.contains(plate))
                    && SimulationRunner.rejectionReason(connection, runId, request) == null;
            var suggested = eligible ? allocator.recommend(request, approach.at(), states, bookedSpot) : null;
            Long atBay = suggested == null ? null : approach.at() + request.parkDelay() + suggested.trafficDelay();
            String bay = suggested == null ? bookedSpot : suggested.spotId();
            String zone = bay == null ? null : spotZones.get(bay);
            String terminal = request.flight().terminalId();
            vehicles.add(new Vehicle(approach.number(), approach.at(), plate,
                    Math.floorMod(approach.number(), 2) == 0 ? "G2" : "G1", zone, bay, terminal, atBay,
                    suggested == null ? Status.RECHECK : booked ? Status.BOOKED : Status.PREVIEW));
            if (suggested != null) {
                states.put(bay, SpotStatus.PENDING);
                projectedPlates.add(plate);
                if (request.flight().departure()) {
                    addWalk(walks, approach.number(), clock, until, bay, terminal,
                            request.flight().number(), atBay);
                }
            }
            if (approach.number() > 0 && ++ordinary < VEHICLE_LIMIT) {
                long next = approach.at() + request.nextArrivalDelay();
                if (next <= Math.min(end, until)) {
                    queue.add(new Approach(next, approach.number() + 1));
                }
            }
        }
        return snapshot(clock, List.copyOf(vehicles), walks);
    }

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

    private void readWalking(Connection connection, long runId,
            long clock, long until, List<Walk> walks) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT s.arrival_number, s.spot_id, s.terminal_id, f.flight_number,
                       COALESCE(s.parked_at, e.executes_at) AS at_bay
                FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_flight f ON f.flight_id = s.flight_id
                LEFT JOIN parking_simulation.sim_event e ON e.run_id = s.run_id AND e.reference_number = s.arrival_number
                    AND e.event_type = 'PARK' AND NOT e.processed
                WHERE s.run_id = ? AND s.state IN ('PENDING', 'PARKED') AND f.direction = 'DEPARTURE'
                    AND COALESCE(s.parked_at, e.executes_at) BETWEEN ? AND ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, clock - WALK_LOOKBACK_SECONDS);
            query.setLong(3, until);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    addWalk(walks, rows.getLong(1), clock, until, rows.getString(2), rows.getString(3),
                            rows.getString(4), rows.getLong(5));
                }
            }
        }
    }

    private void addWalk(List<Walk> walks, long number, long clock, long until,
            String bay, String terminal, String flight, long atBay) {
        var distance = airport.walkingDistanceMeters(bay, terminal);
        if (distance.isEmpty()) {
            return;
        }
        long at = atBay + 40 + Math.round(distance.getAsInt() / 1.3);
        if (at > clock && at <= until) {
            String zone = spotZones.get(bay);
            int people = 1 + Math.floorMod(Long.hashCode(number * 0x9E3779B97F4A7C15L), 4);
            walks.add(new Walk(number, at, people, zone, bay, terminal, flight, distance.getAsInt()));
        }
    }

    private static Snapshot snapshot(long clock, List<Vehicle> vehicles, List<Walk> walks) {
        return new Snapshot(clock, vehicles, walks.stream().sorted(Comparator.comparingLong(Walk::at)
                .thenComparingLong(Walk::number)).limit(WALK_LIMIT).toList());
    }

    private record Approach(long at, long number) { }

    public record Snapshot(Long clock, List<Vehicle> vehicles, List<Walk> walks) {
        public static final Snapshot EMPTY = new Snapshot(null, List.of(), List.of());
    }

    public enum Status {
        PREVIEW("Preview"), BOOKED("Booked"), RECHECK("Recheck at entry");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record Vehicle(long number, long at, String plate, String gate, String zone, String bay, String terminal,
            Long atBay, Status status) { }

    public record Walk(long number, long at, int people, String zone, String bay, String terminal, String flight,
            int distance) { }
}
