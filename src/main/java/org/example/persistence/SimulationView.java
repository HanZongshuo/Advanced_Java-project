/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.persistence;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.ParkingViolation;
import org.example.simulation.LaneClosures;

//A consistent live or historical projection of committed simulator data.
public record SimulationView(Long startAt, Long liveAt, Long shownAt, boolean pendingEvents,
        Map<String, SpotStatus> states, Map<String, Assignment> assignments, List<Edge> events, ExitFlow exitFlow,
        RejectionFlow rejectionFlow, Map<String, Booking> bookings, SecurityView security, Map<String, Long> laneClosures) {

    static SimulationView read(Connection connection, String airportId, Long replayAt, Long replayRun) throws SQLException {
        var states = new HashMap<String, SpotStatus>();
        try (var query = connection.createStatement();
                var rows = query.executeQuery("SELECT spot_id, status FROM mia_parking_spot")) {
            while (rows.next()) {
                states.put(rows.getString(1), SpotStatus.valueOf(rows.getString(2)));
            }
        }

        Run run = findRun(connection, airportId, replayRun);
        if (run == null) {
            return new SimulationView(null, null, null, false, Map.copyOf(states), Map.of(), List.of(),
                    ExitFlow.EMPTY, RejectionFlow.EMPTY, Map.of(), SecurityView.EMPTY, Map.of());
        }
        long shown = replayAt == null ? run.liveAt() : Math.clamp(replayAt, run.startAt(), run.liveAt());
        if (replayAt != null || replayRun != null) {
            readBaseline(connection, run.id(), states);
        }
        Map<String, Assignment> assignments = readAssignments(connection, run.id(), shown);
        if (replayAt != null || replayRun != null) {
            assignments.forEach((spot, assignment) -> states.put(spot, assignment.status()));
        }
        var bookings = readBookings(connection, run.id(), shown);
        bookings.forEach((spot, booking) -> states.replace(spot, SpotStatus.AVAILABLE, SpotStatus.BOOKED));
        var security = readSecurity(connection, run.id(), shown);
        security.activeSpots().forEach((spot, violation) -> states.put(spot,
                violation.type() == ParkingViolation.UNAUTHORIZED_PARKING ? SpotStatus.UNAUTHORIZED : SpotStatus.OVERTIME));
        var closures = LaneClosures.active(connection, run.id(), shown);
        if (replayAt != null || replayRun != null) org.example.maintenance.MaintenanceService.project(connection, run.id(), shown, states);
        return new SimulationView(run.startAt(), run.liveAt(), shown, run.pending() || !closures.isEmpty(), Map.copyOf(states),
                Map.copyOf(assignments), readEvents(connection, run.id(), shown), readExitFlow(connection, run.id(), shown),
                readSpaceRejections(connection, run.id(), shown), bookings, security, closures);
    }

    private static Run findRun(Connection connection, String airportId, Long replayRun) throws SQLException {
        if (!hasTable(connection, "sim_run")) {
            return null;
        }
        String pendingChecks = hasTable(connection, "sim_compliance_event") ? """
                OR EXISTS(SELECT 1 FROM parking_simulation.sim_compliance_event c
                          WHERE c.run_id = r.run_id AND NOT c.processed)
                """ : "";
        if (hasTable(connection, "maintenance_fault_event"))
            pendingChecks += " OR EXISTS(SELECT 1 FROM parking_simulation.maintenance_fault_event d WHERE d.run_id=r.run_id AND NOT d.processed AND NOT d.cancelled)";
        if (hasTable(connection, "settlement_auto_job"))
            pendingChecks += " OR EXISTS(SELECT 1 FROM parking_simulation.settlement_auto_job a WHERE a.run_id=r.run_id AND a.state IN ('PENDING','RETRY'))";
        try (var query = connection.prepareStatement("""
                SELECT r.run_id, r.virtual_at,
                       (SELECT MIN(e.executes_at) FROM parking_simulation.sim_event e
                        WHERE e.run_id = r.run_id) AS start_at,
                       EXISTS(SELECT 1 FROM parking_simulation.sim_event e
                              WHERE e.run_id = r.run_id AND NOT e.processed) %s AS pending
                FROM parking_simulation.sim_run r
                WHERE r.layout_database = DATABASE() AND r.airport_id = ? %s
                ORDER BY r.run_id DESC LIMIT 1
                """.formatted(pendingChecks, replayRun == null ? "" : "AND r.run_id = ?"))) {
            query.setString(1, airportId);
            if (replayRun != null) query.setLong(2, replayRun);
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
        boolean maintenance = hasTable(connection, "maintenance_operation");
        String historicalSpot = maintenance ? """
                COALESCE((SELECT o.spot_id FROM parking_simulation.maintenance_operation o
                          WHERE o.run_id=s.run_id AND o.session_id=s.session_id
                            AND o.operation_kind='REROUTE' AND o.result='REROUTED' AND o.virtual_at>?
                          ORDER BY o.virtual_at,o.sequence_no LIMIT 1),s.spot_id)
                """ : "s.spot_id";
        try (var query = connection.prepareStatement("""
                SELECT %s AS spot_id, s.plate, s.user_category, s.vehicle_type, s.terminal_id,
                       IF(g.session_id IS NULL OR g.departure_flight IS NOT NULL OR g.arrival_flight IS NOT NULL,
                           f.flight_number, NULL) AS flight_number, f.direction, f.scheduled_at,
                       s.subscription_number, s.subscription_valid,
                       s.parked_at, e.executes_at, s.charging_required, s.accessible_required, s.electric, s.user_id
                FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_flight f ON f.flight_id = s.flight_id
                LEFT JOIN parking_simulation.sim_entry_gate g ON g.session_id=s.session_id
                LEFT JOIN parking_simulation.sim_event e ON e.run_id = s.run_id
                    AND e.event_type = 'PARK' AND e.reference_number = s.arrival_number
                WHERE s.run_id = ? AND s.spot_id IS NOT NULL AND s.arrived_at <= ?
                    AND (s.left_spot_at IS NULL OR s.left_spot_at > ?)
                """.formatted(historicalSpot))) {
            int parameter = 1;
            if (maintenance) query.setLong(parameter++, time);
            query.setLong(parameter++, runId);
            query.setLong(parameter++, time);
            query.setLong(parameter, time);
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
        List<Departure> waiting = new ArrayList<>();
        boolean gateLog = hasTable(connection, "settlement_airport_gate");
        String gateJoin = gateLog
                ? "LEFT JOIN parking_simulation.settlement_airport_gate g ON g.session_id = s.session_id" : "";
        String gateFields = gateLog ? "g.arrived_at, g.gate_id, CASE WHEN g.checked_at <= ? THEN g.message END"
                : "NULL, NULL, NULL";
        try (var query = connection.prepareStatement("""
                SELECT s.session_id, s.plate, s.spot_id, s.left_spot_at, %s, %s
                FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_event e ON e.run_id = s.run_id AND e.event_type = 'EXIT'
                    AND e.reference_number = s.arrival_number
                %s
                WHERE s.run_id = ? AND s.left_spot_at <= ?
                    AND (s.exited_at IS NULL OR s.exited_at > ?)
                ORDER BY 5, s.session_id
                """.formatted(gateLog ? "COALESCE(g.arrived_at, e.executes_at)" : "e.executes_at", gateFields, gateJoin))) {
            int parameter = 1;
            if (gateLog) query.setLong(parameter++, time);
            query.setLong(parameter++, runId);
            query.setLong(parameter++, time);
            query.setLong(parameter, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    Long gateAt = rows.getObject(6, Long.class);
                    if (gateAt != null && gateAt <= time) {
                        waiting.add(new Departure(rows.getLong(1), rows.getString(2), rows.getString(3),
                                rows.getLong(4), gateAt, gateAt, rows.getString(7), rows.getString(8), ExitStage.WAITING));
                    } else {
                        enRoute.add(new Departure(rows.getLong(1), rows.getString(2), rows.getString(3),
                                rows.getLong(4), rows.getLong(5), null, null, null, ExitStage.DRIVING));
                    }
                }
            }
        }

        List<Departure> recent = new ArrayList<>();
        int total = 0;
        try (var query = connection.prepareStatement("""
                SELECT s.session_id, s.plate, s.spot_id, s.left_spot_at, s.exited_at,
                       COUNT(*) OVER () AS exited_count, %s
                FROM parking_simulation.sim_session s
                %s
                WHERE s.run_id = ? AND s.exited_at <= ?
                ORDER BY s.exited_at DESC, s.session_id DESC LIMIT 12
                """.formatted(gateLog ? "g.arrived_at, g.gate_id" : "NULL, NULL", gateJoin))) {
            query.setLong(1, runId);
            query.setLong(2, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    total = rows.getInt("exited_count");
                    recent.add(new Departure(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getLong(4),
                            rows.getLong(5), rows.getObject(7, Long.class), rows.getString(8), null, ExitStage.EXITED));
                }
            }
        }
        return new ExitFlow(List.copyOf(enRoute), List.copyOf(waiting), List.copyOf(recent), total);
    }

    private static RejectionFlow readSpaceRejections(Connection connection, long runId, long time)
            throws SQLException {
        var recent = new ArrayList<RejectedArrival>();
        int total = 0;
        try (var query = connection.prepareStatement("""
                SELECT plate, vehicle_type, arrived_at, COUNT(*) OVER () AS rejected_count
                FROM parking_simulation.sim_session
                WHERE run_id = ? AND arrived_at <= ? AND rejection_reason = 'NO_ELIGIBLE_SPACE'
                ORDER BY arrived_at DESC, session_id DESC LIMIT 6
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    total = rows.getInt("rejected_count");
                    recent.add(new RejectedArrival(rows.getString("plate"), rows.getString("vehicle_type"),
                            rows.getLong("arrived_at")));
                }
            }
        }
        return new RejectionFlow(List.copyOf(recent), total);
    }

    private static Map<String, Booking> readBookings(Connection connection, long runId, long time)
            throws SQLException {
        if (!hasTable(connection, "sim_reservation")) {
            return Map.of();
        }
        var bookings = new HashMap<String, Booking>();
        try (var query = connection.prepareStatement("""
                SELECT b.spot_id, b.plate, d.user_id, b.arrival_at
                FROM parking_simulation.sim_reservation b
                JOIN parking_simulation.sim_driver d ON d.run_id = b.run_id AND d.license_plate = b.plate
                WHERE b.run_id = ? AND b.held_at <= ? AND (b.closed_at IS NULL OR b.closed_at > ?)
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            query.setLong(3, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    bookings.put(rows.getString("spot_id"), new Booking(rows.getString("plate"),
                            rows.getString("user_id"), rows.getLong("arrival_at")));
                }
            }
        }
        return Map.copyOf(bookings);
    }

    private static SecurityView readSecurity(Connection connection, long runId, long time) throws SQLException {
        if (!hasTable(connection, "sim_security_notice")) {
            return SecurityView.EMPTY;
        }
        var notices = new ArrayList<SecurityNotice>();
        try (var query = connection.prepareStatement("""
                SELECT v.*, n.recipient
                FROM (SELECT * FROM parking_simulation.sim_violation WHERE run_id = ? AND detected_at <= ?
                      ORDER BY detected_at DESC, violation_id DESC LIMIT 8) v
                JOIN parking_simulation.sim_security_notice n USING (violation_id)
                ORDER BY v.detected_at DESC, v.violation_id DESC, n.recipient
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    notices.add(new SecurityNotice(SecurityRecipient.valueOf(rows.getString("recipient")),
                            readViolation(rows)));
                }
            }
        }
        var activeSpots = new HashMap<String, Violation>();
        try (var query = connection.prepareStatement("""
                SELECT v.* FROM parking_simulation.sim_violation v
                JOIN parking_simulation.sim_session s USING (run_id, arrival_number)
                WHERE v.run_id = ? AND v.detected_at <= ? AND (v.resolved_at IS NULL OR v.resolved_at > ?)
                    AND v.violation_type IN ('UNAUTHORIZED_PARKING', 'PARKING_OVERTIME')
                    AND (s.left_spot_at IS NULL OR s.left_spot_at > ?)
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            query.setLong(3, time);
            query.setLong(4, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    Violation violation = readViolation(rows);
                    activeSpots.put(violation.observedSpot(), violation);
                }
            }
        }
        var waivedParking = new HashMap<String, Violation>();
        try (var query = connection.prepareStatement("""
                SELECT * FROM parking_simulation.sim_violation
                WHERE run_id = ? AND violation_type = 'UNAUTHORIZED_PARKING'
                    AND detected_at <= ? AND resolved_at <= ?
                ORDER BY detected_at, violation_id
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            query.setLong(3, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var violation = readViolation(rows);
                    waivedParking.put(violation.assignedSpot(), violation);
                }
            }
        }
        return new SecurityView(List.copyOf(notices), Map.copyOf(activeSpots), Map.copyOf(waivedParking));
    }

    private static Violation readViolation(ResultSet rows) throws SQLException {
        return new Violation(ParkingViolation.valueOf(rows.getString("violation_type")),
                rows.getLong("detected_at"), rows.getString("observed_plate"), rows.getString("assigned_spot_id"),
                rows.getString("observed_spot_id"), rows.getBigDecimal("penalty_amount"), rows.getString("currency"));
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

    public record ExitFlow(List<Departure> enRoute, List<Departure> waiting, List<Departure> recent, int exited) {
        public static final ExitFlow EMPTY = new ExitFlow(List.of(), List.of(), List.of(), 0);
    }

    public enum ExitStage {
        DRIVING("Driving to exit"), WAITING("Waiting at exit"), EXITED("Exited");

        private final String label;

        ExitStage(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record Departure(long sessionId, String plate, String spotId, long leftSpotAt, long exitAt,
            Long gateArrivedAt, String gate, String reason, ExitStage stage) {
        public double progress(long time) {
            return Math.clamp((time - leftSpotAt) / (double) Math.max(1, exitAt - leftSpotAt), 0, 1);
        }
    }

    public record RejectionFlow(List<RejectedArrival> recent, int total) {
        public static final RejectionFlow EMPTY = new RejectionFlow(List.of(), 0);
    }

    public record RejectedArrival(String plate, String vehicle, long arrivedAt) {
    }

    public enum SecurityRecipient {
        CONTROL_CENTER("Control center"), MOBILE_SECURITY("Mobile security");

        private final String label;

        SecurityRecipient(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public record SecurityView(List<SecurityNotice> notices, Map<String, Violation> activeSpots,
            Map<String, Violation> waivedParking) {
        public SecurityView(List<SecurityNotice> notices, Map<String, Violation> activeSpots) {
            this(notices, activeSpots, Map.of());
        }
        public static final SecurityView EMPTY = new SecurityView(List.of(), Map.of());
    }

    public record SecurityNotice(SecurityRecipient recipient, Violation violation) {
    }

    public record Violation(ParkingViolation type, long detectedAt, String plate, String assignedSpot,
            String observedSpot, BigDecimal penalty, String currency) {
    }

    public record Booking(String plate, String userId, long arrivalAt) {
    }

    public record Edge(long time, String type, String plate, String spot, String rejection) {
    }
}
