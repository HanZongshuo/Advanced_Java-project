package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import org.example.billing.BillingService;
import org.example.model.ParkingSpot.SpotStatus;

/** Applies the virtual sensor and exit events after a space has been reserved. */
final class ParkingLifecycleSimulator {
    private final BillingService billing;

    ParkingLifecycleSimulator(BillingService billing) {
        this.billing = billing;
    }

    void process(Connection connection, SimulationRunner.Run run, SimulationRunner.Event event) throws SQLException {
        Session session = readSession(connection, run.id(), event.reference());
        long at = event.at();
        switch (event.type()) {
            case PARK -> {
                update(connection, """
                        UPDATE parking_simulation.sim_session SET state = 'PARKED', parked_at = ?
                        WHERE session_id = ? AND state = 'PENDING'
                        """, at, session.id());
                requireSpotTransition(connection, session.spotId(), SpotStatus.PENDING, SpotStatus.OCCUPIED);
                SimulationRunner.enqueue(connection, run.id(), at + session.expectedSeconds(),
                        SimulationRunner.EventType.LEAVE_SPOT, event.reference());
            }
            case LEAVE_SPOT -> {
                update(connection, """
                        UPDATE parking_simulation.sim_session SET state = 'LEFT_SPOT', left_spot_at = ?,
                            billable_seconds = ? - parked_at
                        WHERE session_id = ? AND state = 'PARKED' AND parked_at IS NOT NULL
                        """, at, at, session.id());
                requireSpotTransition(connection, session.spotId(), SpotStatus.OCCUPIED, SpotStatus.AVAILABLE);
                billing.issue(connection, session.id(), at);
                SimulationRunner.enqueue(connection, run.id(), at + 120,
                        SimulationRunner.EventType.EXIT, event.reference());
            }
            case EXIT -> update(connection, """
                    UPDATE parking_simulation.sim_session SET state = 'EXITED', exited_at = ?
                    WHERE session_id = ? AND state = 'LEFT_SPOT'
                    """, at, session.id());
            case ARRIVAL -> throw new IllegalArgumentException("Arrival is not a parking lifecycle event");
        }
    }

    static boolean changeSpot(Connection connection, String spotId, SpotStatus expected, SpotStatus next)
            throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE mia_parking_spot SET status = ? WHERE spot_id = ? AND status = ?
                """)) {
            update.setString(1, next.name());
            update.setString(2, spotId);
            update.setString(3, expected.name());
            return update.executeUpdate() == 1;
        }
    }

    private static void requireSpotTransition(Connection connection, String spotId, SpotStatus expected,
            SpotStatus next) throws SQLException {
        if (!changeSpot(connection, spotId, expected, next)) {
            throw new SQLException("Unexpected parking status for " + spotId + "; lifecycle event remains pending");
        }
    }

    private static Session readSession(Connection connection, long runId, long arrivalNumber) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT session_id, spot_id, expected_seconds FROM parking_simulation.sim_session
                WHERE run_id = ? AND arrival_number = ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, arrivalNumber);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Missing parking session for arrival " + arrivalNumber);
                }
                return new Session(rows.getLong(1), rows.getString(2), rows.getLong(3));
            }
        }
    }

    private static void update(Connection connection, String sql, long... values) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                query.setLong(index + 1, values[index]);
            }
            if (query.executeUpdate() != 1) {
                throw new SQLException("Unexpected parking session state; event remains pending");
            }
        }
    }

    private record Session(long id, String spotId, long expectedSeconds) {
    }
}
