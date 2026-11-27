package org.example.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.example.model.ParkingSpot.SpotStatus;

/** A consistent live or historical projection of committed simulator data. */
public record SimulationView(Long startAt, Long liveAt, Long shownAt, boolean pendingEvents,
        Map<String, SpotStatus> states, Map<String, Assignment> assignments, List<Edge> events, ExitFlow exitFlow) {

    static SimulationView read(Connection connection, String airportId, Long replayAt) throws SQLException {
        var states = new HashMap<String, SpotStatus>();
        try (var query = connection.createStatement();
                var rows = query.executeQuery("SELECT spot_id, status FROM mia_parking_spot")) {
            while (rows.next()) {
                states.put(rows.getString(1), SpotStatus.valueOf(rows.getString(2)));
            }
        }

        Run run = findRun(connection, airportId);
        if (run == null) {
            return new SimulationView(null, null, null, false, Map.copyOf(states), Map.of(), List.of(),
                    ExitFlow.EMPTY);
        }
        long shown = replayAt == null ? run.liveAt() : Math.clamp(replayAt, run.startAt(), run.liveAt());
        if (replayAt != null) {
            readBaseline(connection, run.id(), states);
        }
        Map<String, Assignment> assignments = readAssignments(connection, run.id(), shown);
        if (replayAt != null) {
            assignments.forEach((spot, assignment) -> states.put(spot, assignment.status()));
        }
        return new SimulationView(run.startAt(), run.liveAt(), shown, run.pending(), Map.copyOf(states),
                Map.copyOf(assignments), readEvents(connection, run.id(), shown), readExitFlow(connection, run.id(), shown));
    }

    private static Run findRun(Connection connection, String airportId) throws SQLException {
        if (!hasTable(connection, "sim_run")) {
            return null;
        }
        try (var query = connection.prepareStatement("""
                SELECT r.run_id, r.virtual_at,
                       (SELECT MIN(e.executes_at) FROM parking_simulation.sim_event e
                        WHERE e.run_id = r.run_id) AS start_at,
                       EXISTS(SELECT 1 FROM parking_simulation.sim_event e
                              WHERE e.run_id = r.run_id AND NOT e.processed) AS pending
                FROM parking_simulation.sim_run r
                WHERE r.layout_database = DATABASE() AND r.airport_id = ?
                """)) {
            query.setString(1, airportId);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new Run(rows.getLong(1), rows.getLong(2), rows.getLong(3),
                        rows.getBoolean(4)) : null;
            }
        }
    }

    private static void readBaseline(Connection connection, long runId, Map<String, SpotStatus> states)
            throws SQLException {
        int restored = 0;
        if (hasTable(connection, "sim_spot_baseline")) {
            try (var query = connection.prepareStatement("""
                    SELECT spot_id, status FROM parking_simulation.sim_spot_baseline WHERE run_id = ?
                    """)) {
                query.setLong(1, runId);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        states.put(rows.getString(1), SpotStatus.valueOf(rows.getString(2)));
                        restored++;
                    }
                }
            }
        }
        if (restored == 0) {
            // Older runs did not record a baseline. Their first reservation required an available spot.
            try (var query = connection.prepareStatement("""
                    SELECT DISTINCT spot_id FROM parking_simulation.sim_session
                    WHERE run_id = ? AND spot_id IS NOT NULL
                    """)) {
                query.setLong(1, runId);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        states.put(rows.getString(1), SpotStatus.AVAILABLE);
                    }
                }
            }
        }
    }

    private static Map<String, Assignment> readAssignments(Connection connection, long runId, long time)
            throws SQLException {
        var assignments = new HashMap<String, Assignment>();
        try (var query = connection.prepareStatement("""
                SELECT s.spot_id, s.plate, s.user_category, s.vehicle_type, s.terminal_id,
                       f.flight_number, f.direction, f.scheduled_at, s.subscription_number, s.subscription_valid,
                       s.parked_at, e.executes_at, s.charging_required, s.accessible_required, s.electric, s.user_id
                FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_flight f ON f.flight_id = s.flight_id
                LEFT JOIN parking_simulation.sim_event e ON e.run_id = s.run_id
                    AND e.event_type = 'PARK' AND e.reference_number = s.arrival_number
                WHERE s.run_id = ? AND s.spot_id IS NOT NULL AND s.arrived_at <= ?
                    AND (s.left_spot_at IS NULL OR s.left_spot_at > ?)
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            query.setLong(3, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    Long parkedAt = rows.getObject("parked_at", Long.class);
                    boolean parked = parkedAt != null && parkedAt <= time;
                    assignments.put(rows.getString("spot_id"), new Assignment(rows.getString("plate"),
                            rows.getString("user_id"), rows.getString("user_category"), rows.getString("vehicle_type"),
                            rows.getString("terminal_id"), rows.getString("flight_number"), rows.getString("direction"),
                            rows.getLong("scheduled_at"), rows.getString("subscription_number"),
                            rows.getBoolean("subscription_valid"), parked ? SpotStatus.OCCUPIED : SpotStatus.PENDING,
                            parked ? parkedAt : rows.getObject("executes_at", Long.class),
                            rows.getBoolean("charging_required"), rows.getBoolean("accessible_required"),
                            rows.getBoolean("electric")));
                }
            }
        }
        return assignments;
    }

    private static List<Edge> readEvents(Connection connection, long runId, long time) throws SQLException {
        var events = new ArrayList<Edge>();
        try (var query = connection.prepareStatement("""
                SELECT e.executes_at, e.event_type, s.plate, s.spot_id, s.rejection_reason
                FROM parking_simulation.sim_event e
                LEFT JOIN parking_simulation.sim_session s ON s.run_id = e.run_id
                     AND s.arrival_number = e.reference_number
                WHERE e.run_id = ? AND e.processed AND e.executes_at <= ?
                ORDER BY e.executes_at DESC, e.event_id DESC LIMIT 40
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    events.add(new Edge(rows.getLong(1), rows.getString(2), rows.getString(3),
                            rows.getString(4), rows.getString(5)));
                }
            }
        }
        return List.copyOf(events);
    }

    private static ExitFlow readExitFlow(Connection connection, long runId, long time) throws SQLException {
        List<Departure> enRoute = new ArrayList<>();
        try (var query = connection.prepareStatement("""
                SELECT s.plate, s.spot_id, s.left_spot_at, e.executes_at
                FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_event e ON e.run_id = s.run_id AND e.event_type = 'EXIT'
                    AND e.reference_number = s.arrival_number
                WHERE s.run_id = ? AND s.left_spot_at <= ?
                    AND (s.exited_at IS NULL OR s.exited_at > ?)
                ORDER BY e.executes_at, e.event_id
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            query.setLong(3, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    enRoute.add(new Departure(rows.getString(1), rows.getString(2), rows.getLong(3), rows.getLong(4)));
                }
            }
        }

        List<Departure> recent = new ArrayList<>();
        int total;
        try (var query = connection.prepareStatement("""
                SELECT plate, spot_id, left_spot_at, exited_at, COUNT(*) OVER () AS exited_count
                FROM parking_simulation.sim_session
                WHERE run_id = ? AND exited_at <= ?
                ORDER BY exited_at DESC, session_id DESC LIMIT 6
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            try (var rows = query.executeQuery()) {
                total = 0;
                while (rows.next()) {
                    total = rows.getInt("exited_count");
                    recent.add(new Departure(rows.getString(1), rows.getString(2), rows.getLong(3), rows.getLong(4)));
                }
            }
        }
        return new ExitFlow(List.copyOf(enRoute), List.copyOf(recent), total);
    }

    private static boolean hasTable(Connection connection, String name) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM information_schema.tables
                WHERE table_schema = 'parking_simulation' AND table_name = ?
                """)) {
            query.setString(1, name);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private record Run(long id, long liveAt, long startAt, boolean pending) {
    }

    public record Assignment(String plate, String userId, String category, String vehicle, String terminal,
            String flight, String direction, long flightAt, String subscription, boolean subscriptionValid,
            SpotStatus status, Long parkedOrDueAt, boolean charging, boolean accessible, boolean electric) {
    }

    public record ExitFlow(List<Departure> enRoute, List<Departure> recent, int exited) {
        public static final ExitFlow EMPTY = new ExitFlow(List.of(), List.of(), 0);
    }

    public record Departure(String plate, String spotId, long leftSpotAt, long exitAt) {
        public double progress(long time) {
            return Math.clamp((time - leftSpotAt) / (double) Math.max(1, exitAt - leftSpotAt), 0, 1);
        }
    }

    public record Edge(long time, String type, String plate, String spot, String rejection) {
    }
}
