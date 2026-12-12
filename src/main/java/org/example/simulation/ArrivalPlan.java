/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.example.model.AllocationRequest.FlightChoice;
import org.example.model.AllocationRequest;
import org.example.simulation.ArrivalSimulator.Generated;

final class ArrivalPlan {
    private static final long LOOKAHEAD = 1_800;

    private ArrivalPlan() { }

    static void initialize(Connection connection, SimulationRunner.Run run, ArrivalSimulator simulator)
            throws SQLException {
        var bookings = new ArrayList<Slot>();
        Slot first = null;
        try (var query = connection.prepareStatement("""
                SELECT e.reference_number, e.executes_at, b.plate
                FROM parking_simulation.sim_event e
                LEFT JOIN parking_simulation.sim_reservation b ON b.run_id=e.run_id
                    AND -b.reservation_id=e.reference_number
                LEFT JOIN parking_simulation.sim_arrival_plan p ON p.run_id=e.run_id
                    AND p.arrival_number=e.reference_number
                WHERE e.run_id=? AND e.event_type='ARRIVAL' AND NOT e.processed AND p.arrival_number IS NULL
                ORDER BY e.executes_at, e.event_id
                """)) {
            query.setLong(1, run.id());
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var slot = new Slot(rows.getLong(1), rows.getLong(2), rows.getString(3));
                    if (slot.number() < 0) bookings.add(slot);
                    else first = slot;
                }
            }
        }
        if (first != null) fill(connection, run, simulator, first.number(), first.at());
        for (Slot booking : bookings) {
            var request = simulator.generate(connection, run.id(), run.seed(), booking.number(), booking.at(), booking.plate());
            insert(connection, run.id(), booking.number(), booking.at(), request);
        }
    }

    static void fill(Connection connection, SimulationRunner.Run run, ArrivalSimulator simulator,
            long number, long plannedAt) throws SQLException {
        long until = Math.min(run.arrivalEndAt(), plannedAt + LOOKAHEAD);
        try (var query = connection.prepareStatement("""
                SELECT arrival_number, planned_at + next_delay
                FROM parking_simulation.sim_arrival_plan WHERE run_id=? AND arrival_number>0
                ORDER BY arrival_number DESC LIMIT 1
                """)) {
            query.setLong(1, run.id());
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    number = rows.getLong(1) + 1;
                    plannedAt = rows.getLong(2);
                }
            }
        }
        while (plannedAt <= until) {
            var request = simulator.generate(connection, run.id(), run.seed(), number, plannedAt, null);
            insert(connection, run.id(), number++, plannedAt, request);
            plannedAt += request.nextArrivalDelay();
        }
    }

    private static void insert(Connection connection, long runId, long number, long at, Generated generated) throws SQLException {
        var request = generated.request();
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_arrival_plan
                (run_id, arrival_number, planned_at, plate, flight_id, expected_seconds, electric, charging_required, accessible_required,
                 next_delay, park_delay)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setLong(1, runId);
            insert.setLong(2, number);
            insert.setLong(3, at);
            insert.setString(4, request.driver().plate());
            insert.setLong(5, request.flight().id());
            insert.setLong(6, request.expectedSeconds());
            insert.setBoolean(7, request.electric());
            insert.setBoolean(8, request.charging());
            insert.setBoolean(9, request.accessible());
            insert.setLong(10, generated.nextArrivalDelay());
            insert.setLong(11, generated.parkDelay());
            insert.executeUpdate();
        }
    }

    static Planned read(Connection connection, ArrivalSimulator simulator, long runId, long number, long at)
            throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT p.*, f.terminal_id, f.direction, f.scheduled_at, f.flight_number, f.airline_code, f.remote_airport_code
                FROM parking_simulation.sim_arrival_plan p
                JOIN parking_simulation.sim_flight f ON f.flight_id=p.flight_id
                WHERE p.run_id=? AND p.arrival_number=?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, number);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return null;
                var flight = new FlightChoice(rows.getLong("flight_id"), rows.getString("terminal_id"),
                        rows.getString("direction").equals("DEPARTURE"), rows.getLong("scheduled_at"),
                        rows.getString("flight_number"), rows.getString("airline_code"), rows.getString("remote_airport_code"));
                return new Planned(rows.getLong("planned_at"), ArrivalSimulator.restore(
                        simulator.driver(rows.getString("plate")), flight, at, rows.getBoolean("electric"),
                        rows.getBoolean("charging_required"), rows.getBoolean("accessible_required"), rows.getLong("expected_seconds"),
                        rows.getLong("next_delay"), rows.getLong("park_delay")));
            }
        }
    }

    static List<Slot> upcoming(Connection connection, long runId, long until, int limit) throws SQLException {
        var slots = new ArrayList<Slot>();
        try (var query = connection.prepareStatement("""
                (SELECT p.arrival_number, p.planned_at, p.plate FROM parking_simulation.sim_arrival_plan p
                 WHERE p.run_id=? AND p.arrival_number>0 AND p.planned_at<=?
                     AND p.arrival_number >= (SELECT e.reference_number FROM parking_simulation.sim_event e
                         WHERE e.run_id=p.run_id AND e.event_type='ARRIVAL' AND NOT e.processed
                             AND e.reference_number>0 LIMIT 1)
                 ORDER BY p.arrival_number LIMIT ?)
                UNION ALL
                (SELECT p.arrival_number, p.planned_at, p.plate FROM parking_simulation.sim_arrival_plan p
                 JOIN parking_simulation.sim_event e ON e.run_id=p.run_id AND e.reference_number=p.arrival_number
                     AND e.event_type='ARRIVAL' AND NOT e.processed
                 WHERE p.run_id=? AND p.arrival_number<0 AND p.planned_at<=?)
                ORDER BY planned_at, arrival_number
                """)) {
            query.setLong(1, runId);
            query.setLong(2, until);
            query.setInt(3, limit);
            query.setLong(4, runId);
            query.setLong(5, until);
            try (var rows = query.executeQuery()) {
                while (rows.next()) slots.add(new Slot(rows.getLong(1), rows.getLong(2), rows.getString(3)));
            }
        }
        return slots;
    }

    record Slot(long number, long at, String plate) { }
    record Planned(long at, Generated generated) {
        AllocationRequest request() { return generated.request(); }
        long nextArrivalDelay() { return generated.nextArrivalDelay(); }
    }
}
