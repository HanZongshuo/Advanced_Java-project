/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.statistics;

import static org.example.statistics.ParkingStatistics.*;
import java.sql.*;
import java.util.*;
import org.example.settlement.SettlementService.Connections;

public final class StatisticsService {
    private final Connections connections;
    private final String airport;
    public StatisticsService(Connections connections, String airport) {
        this.connections = Objects.requireNonNull(connections); this.airport = Objects.requireNonNull(airport);
    }
    public Options options() throws SQLException {
        return read(c -> {
            var zones = new ArrayList<String>();
            try (var q = c.createStatement(); var r = q.executeQuery("SELECT zone_id FROM mia_parking_zone ORDER BY zone_id")) {
                while (r.next()) zones.add(r.getString(1));
            }
            var runs = new ArrayList<Run>();
            if (hasTable(c, "sim_run")) {
                try (var q = c.prepareStatement("""
                        SELECT r.run_id,COALESCE((SELECT MIN(e.executes_at) FROM parking_simulation.sim_event e WHERE e.run_id=r.run_id),r.virtual_at),r.virtual_at
                        FROM parking_simulation.sim_run r WHERE r.layout_database=DATABASE() AND r.airport_id=? ORDER BY r.run_id DESC
                        """)) {
                    q.setString(1, airport);
                    try (var r = q.executeQuery()) { while (r.next()) runs.add(new Run(r.getLong(1), r.getLong(2), r.getLong(3))); }
                }
            }
            return new Options(List.copyOf(runs), List.copyOf(zones));
        });
    }
    public Report report(Request request) throws SQLException {
        return read(c -> {
            Run run;
            try (var q = c.prepareStatement("""
                    SELECT r.run_id,COALESCE((SELECT MIN(e.executes_at) FROM parking_simulation.sim_event e WHERE e.run_id=r.run_id),r.virtual_at),r.virtual_at
                    FROM parking_simulation.sim_run r WHERE r.layout_database=DATABASE() AND r.airport_id=? AND r.run_id=?
                    """)) {
                q.setString(1, airport); q.setLong(2, request.run());
                try (var r = q.executeQuery()) {
                    if (!r.next()) throw new SQLException("Run does not belong to this airport/database");
                    run = new Run(r.getLong(1), r.getLong(2), r.getLong(3));
                }
            }
            var notes = new ArrayList<String>();
            var spots = new TreeMap<String, String>();
            try (var q = c.createStatement(); var r = q.executeQuery("SELECT p.spot_id,l.zone_id FROM mia_parking_spot p JOIN mia_parking_lane l ON l.lane_id=p.lane_id")) {
                while (r.next()) spots.put(r.getString(1), r.getString(2));
            }
            if (!request.zone().isEmpty() && !spots.containsValue(request.zone())) throw new IllegalArgumentException("Unknown zone in this airport layout");
            if (hasTable(c, "sim_spot_baseline")) {
                int baseline = 0, occupied = 0, unknown = 0;
                var historicSpots = new TreeMap<String, String>();
                try (var q = c.prepareStatement("SELECT spot_id,status FROM parking_simulation.sim_spot_baseline WHERE run_id=?")) {
                    q.setLong(1, run.id());
                    try (var r = q.executeQuery()) {
                        while (r.next()) {
                            baseline++; String id = r.getString(1);
                            if (spots.containsKey(id)) historicSpots.put(id, spots.get(id)); else unknown++;
                            if (Set.of("OCCUPIED", "UNAUTHORIZED", "OVERTIME").contains(r.getString(2))) occupied++;
                        }
                    }
                }
                if (baseline > 0) { spots = historicSpots; if (unknown > 0) notes.add("Historical bays missing from the current layout were excluded; historical zone capacity may be incomplete."); }
                else notes.add("This run has no bay baseline; configured current-layout capacity is used.");
                if (occupied > 0) notes.add("The initial snapshot contains occupied bays; only occupancy intervals with recorded timestamps can be reconstructed.");
            }
            var sessions = new ArrayList<Session>();
            var intervals = new ArrayList<Interval>();
            boolean violationsRecorded = hasTable(c, "sim_violation");
            String observedBay = violationsRecorded ? "COALESCE(v.observed_spot_id,s.spot_id)" : "s.spot_id";
            String violationsJoin = violationsRecorded ? """
                        LEFT JOIN parking_simulation.sim_violation v ON v.run_id=s.run_id AND v.arrival_number=s.arrival_number
                            AND v.violation_type='UNAUTHORIZED_PARKING' AND v.resolved_at IS NULL AND s.parked_at=v.detected_at
                    """ : "";
            try (var q = c.prepareStatement("""
                        SELECT s.session_id,%s AS spot_id,s.terminal_id,s.arrived_at,s.parked_at,s.left_spot_at,s.exited_at,s.state
                        FROM parking_simulation.sim_session s %s WHERE s.run_id=?
                        """.formatted(observedBay, violationsJoin))) {
                q.setLong(1, run.id());
                try (var r = q.executeQuery()) {
                    while (r.next()) {
                        var s = new Session(r.getLong(1), r.getString(2), r.getString(3), r.getLong(4), r.getObject(5, Long.class),
                                r.getObject(6, Long.class), r.getObject(7, Long.class), !r.getString(8).equals("REJECTED") && r.getString(2) != null);
                        sessions.add(s);
                        if (s.admitted() && s.parked() != null) intervals.add(new Interval(s.spot(), s.parked(), s.left() == null ? Long.MAX_VALUE : s.left()));
                    }
                }
            }
            if (violationsRecorded) {
                try (var q = c.prepareStatement("""
                        SELECT v.observed_spot_id,v.detected_at,v.resolved_at,s.parked_at,s.left_spot_at
                        FROM parking_simulation.sim_violation v JOIN parking_simulation.sim_session s ON s.run_id=v.run_id AND s.arrival_number=v.arrival_number
                        WHERE v.run_id=? AND v.violation_type='UNAUTHORIZED_PARKING' AND v.observed_spot_id IS NOT NULL
                          AND (s.parked_at IS NULL OR v.detected_at<s.parked_at)
                        """)) {
                    q.setLong(1, run.id());
                    try (var r = q.executeQuery()) {
                        while (r.next()) {
                            long end = Long.MAX_VALUE;
                            for (int n = 3; n <= 5; n++) { Long at = r.getObject(n, Long.class); if (at != null) end = Math.min(end, at); }
                            intervals.add(new Interval(r.getString(1), r.getLong(2), end));
                        }
                    }
                }
            }
            return StatisticsCalculator.calculate(request, run, spots, sessions, intervals, notes);
        });
    }
    private static boolean hasTable(Connection c, String name) throws SQLException {
        try (var q = c.prepareStatement("SELECT 1 FROM information_schema.tables WHERE table_schema='parking_simulation' AND table_name=?")) {
            q.setString(1, name); try (var r = q.executeQuery()) { return r.next(); }
        }
    }
    private <T> T read(Read<T> action) throws SQLException {
        try (var c = connections.open()) {
            c.setReadOnly(true); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            try { T result = action.run(c); c.commit(); return result; }
            catch (SQLException | RuntimeException error) { try { c.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); } throw error; }
        }
    }
    @FunctionalInterface private interface Read<T> { T run(Connection c) throws SQLException; }
}
