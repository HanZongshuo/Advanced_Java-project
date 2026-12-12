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

    static void record(Connection c, long run, long number, ParkingViolation type, long at,
            String plate, String assigned, String observed) throws SQLException {
        org.example.application.ParkingEnforcementService.record(new org.example.persistence.JdbcParkingStore(c), run, number, type, at, plate, assigned, observed);
    }
}
