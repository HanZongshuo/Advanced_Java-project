package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

final class Reservations {
    private Reservations() { }

    /** One demonstration appointment per zone, using existing customers and ordinary car spaces. */
    static void seed(Connection connection, SimulationRunner.Run run) throws SQLException {
        long firstArrival = run.virtualAt() + 300;
        if (firstArrival > run.arrivalEndAt()) {
            return;
        }
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM parking_simulation.sim_reservation WHERE run_id = ? LIMIT 1
                """)) {
            query.setLong(1, run.id());
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    return;
                }
            }
        }

        var spots = new ArrayList<String>();
        try (var query = connection.createStatement(); var rows = query.executeQuery("""
                SELECT MIN(p.spot_id) FROM mia_parking_spot p JOIN mia_parking_lane l USING (lane_id)
                WHERE p.status = 'AVAILABLE' AND p.spot_type = 'GENERAL' AND p.vehicle_type = 'CAR'
                    AND NOT p.is_accessible AND NOT p.charging_available
                GROUP BY l.zone_id ORDER BY l.zone_id
                """)) {
            while (rows.next()) {
                spots.add(rows.getString(1));
            }
        }
        try (var drivers = connection.prepareStatement("""
                    SELECT d.license_plate
                    FROM parking_simulation.sim_driver d
                    WHERE d.run_id = ? AND d.category = 'OCCASIONAL'
                        AND d.identity_active AND d.vehicle_type = 'CAR'
                        AND NOT EXISTS (SELECT 1 FROM parking_simulation.sim_session s
                            WHERE s.run_id = d.run_id AND s.plate = d.license_plate
                                AND s.state IN ('PENDING', 'PARKED', 'LEFT_SPOT'))
                    ORDER BY d.license_plate LIMIT ?
                    """);
                var insert = connection.prepareStatement("""
                    INSERT INTO parking_simulation.sim_reservation (run_id, reservation_id, plate, spot_id, held_at, arrival_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """)) {
            drivers.setLong(1, run.id());
            drivers.setInt(2, spots.size());
            try (var rows = drivers.executeQuery()) {
                for (int index = 0; index < spots.size() && rows.next(); index++) {
                    long arrival = firstArrival + 60L * index;
                    if (arrival > run.arrivalEndAt()) {
                        break;
                    }
                    long id = index + 1L;
                    insert.setLong(1, run.id());
                    insert.setLong(2, id);
                    insert.setString(3, rows.getString(1));
                    insert.setString(4, spots.get(index));
                    insert.setLong(5, run.virtualAt());
                    insert.setLong(6, arrival);
                    insert.executeUpdate();
                    // The signed reference separates booked arrivals from the regular arrival sequence.
                    SimulationRunner.enqueue(connection, run.id(), arrival, SimulationRunner.EventType.ARRIVAL, -id);
                }
            }
        }
    }

    static Map<String, Hold> active(Connection connection, long runId, long time) throws SQLException {
        var holds = new HashMap<String, Hold>();
        try (var query = connection.prepareStatement("""
                SELECT reservation_id, plate, spot_id FROM parking_simulation.sim_reservation
                WHERE run_id = ? AND state = 'HELD' AND held_at <= ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    holds.put(rows.getString("spot_id"), new Hold(rows.getLong("reservation_id"),
                            rows.getString("plate"), rows.getString("spot_id")));
                }
            }
        }
        return holds;
    }

    static void close(Connection connection, long runId, long id, long at, boolean assigned) throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_reservation
                SET state = ?, closed_at = ? WHERE run_id = ? AND reservation_id = ? AND state = 'HELD'
                """)) {
            update.setString(1, assigned ? "REDEEMED" : "REJECTED");
            update.setLong(2, at);
            update.setLong(3, runId);
            update.setLong(4, id);
            if (update.executeUpdate() != 1) {
                throw new SQLException("Parking reservation has already been closed");
            }
        }
    }

    record Hold(long id, String plate, String spotId) { }
}
