/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import static org.example.simulation.SimulationRunner.EventType.CHECK_ENTRY;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.example.model.ParkingViolation;
import org.example.simulation.SimulationRunner.EventType;

final class ParkingEnforcement {
    static final int ENTRY_GRACE_SECONDS = 180;
    static final int EXIT_LIMIT_SECONDS = 300;
    static final int NORMAL_EXIT_SECONDS = 120;
    static final int RELOCATION_SECONDS = 120;

    private ParkingEnforcement() { }

    // Distinct reproducible scenarios for ordinary arrivals within each block of 100 requests.
    static boolean demonstration(long arrivalNumber, int slot) {
        return arrivalNumber > 0 && arrivalNumber % 100 == slot;
    }

    static void scheduleArrival(Connection connection, long runId, long arrivalNumber, long plannedAt, boolean delayed)
            throws SQLException {
        long actualAt = plannedAt + (delayed ? 360 : 0);
        SimulationRunner.enqueue(connection, runId, plannedAt + ENTRY_GRACE_SECONDS, CHECK_ENTRY, arrivalNumber);
        SimulationRunner.enqueue(connection, runId, actualAt, EventType.PARK, arrivalNumber);
    }

    static void cancel(Connection connection, long runId, long number, EventType type) throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_compliance_event SET processed = TRUE
                WHERE run_id = ? AND reference_number = ? AND event_type = ? AND NOT processed
                """)) {
            update.setLong(1, runId);
            update.setLong(2, number);
            update.setString(3, type.name());
            update.executeUpdate();
        }
    }

    static void record(Connection connection, long runId, long number, ParkingViolation type, long at,
            String plate, String assigned, String observed) throws SQLException {
        long id;
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_violation
                    (run_id, arrival_number, violation_type, detected_at, observed_plate, assigned_spot_id,
                     observed_spot_id, penalty_amount, currency)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            insert.setLong(1, runId);
            insert.setLong(2, number);
            insert.setString(3, type.name());
            insert.setLong(4, at);
            insert.setString(5, plate);
            insert.setString(6, assigned);
            insert.setString(7, observed);
            insert.setInt(8, type.penalty());
            insert.setString(9, ParkingViolation.CURRENCY);
            insert.executeUpdate();
            try (var keys = insert.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Missing parking violation ID");
                id = keys.getLong(1);
            }
        }
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_security_notice (violation_id, recipient, notified_at)
                VALUES (?, 'CONTROL_CENTER', ?), (?, 'MOBILE_SECURITY', ?)
                """)) {
            insert.setLong(1, id);
            insert.setLong(2, at);
            insert.setLong(3, id);
            insert.setLong(4, at);
            insert.executeUpdate();
        }
    }

    static void resolve(Connection connection, long runId, long number, ParkingViolation type, long at)
            throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_violation SET resolved_at = ?
                WHERE run_id = ? AND arrival_number = ? AND violation_type = ? AND resolved_at IS NULL
                """)) {
            update.setLong(1, at);
            update.setLong(2, runId);
            update.setLong(3, number);
            update.setString(4, type.name());
            update.executeUpdate();
        }
    }

    static String findWrongSpot(Connection connection, long runId, long number, long at) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT candidate.spot_id
                FROM parking_simulation.sim_session s
                JOIN mia_parking_spot assigned ON assigned.spot_id = s.spot_id
                JOIN mia_parking_lane assigned_lane ON assigned_lane.lane_id = assigned.lane_id
                JOIN mia_parking_lane lane ON lane.zone_id = assigned_lane.zone_id
                JOIN mia_parking_spot candidate ON candidate.lane_id = lane.lane_id
                WHERE s.run_id = ? AND s.arrival_number = ? AND candidate.status = 'AVAILABLE'
                    AND candidate.spot_type = 'GENERAL' AND candidate.vehicle_type = s.vehicle_type
                    AND NOT candidate.is_accessible AND NOT candidate.charging_available
                    AND candidate.width_cm >= s.width_cm AND candidate.length_cm >= s.length_cm
                    AND candidate.max_height_cm >= s.height_cm
                    AND NOT EXISTS (SELECT 1 FROM parking_simulation.sim_reservation b
                        WHERE b.run_id = s.run_id AND b.spot_id = candidate.spot_id AND b.state = 'HELD')
                    AND NOT EXISTS (SELECT 1 FROM parking_simulation.sim_lane_closure c
                        WHERE c.run_id = s.run_id AND c.lane_id = candidate.lane_id
                            AND c.closed_at <= ? AND c.reopens_at > ?)
                ORDER BY (candidate.lane_id = assigned.lane_id) DESC,
                         ABS(CAST(candidate.position_in_zone AS SIGNED) - CAST(assigned.position_in_zone AS SIGNED)), candidate.spot_id
                LIMIT 1
                """)) {
            query.setLong(1, runId);
            query.setLong(2, number);
            query.setLong(3, at);
            query.setLong(4, at);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    static String activeWrongSpot(Connection connection, long runId, long number) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT observed_spot_id FROM parking_simulation.sim_violation
                WHERE run_id = ? AND arrival_number = ? AND violation_type = 'UNAUTHORIZED_PARKING'
                    AND resolved_at IS NULL
                """)) {
            query.setLong(1, runId);
            query.setLong(2, number);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SQLException("Missing active unauthorized parking violation");
                return rows.getString(1);
            }
        }
    }
}
