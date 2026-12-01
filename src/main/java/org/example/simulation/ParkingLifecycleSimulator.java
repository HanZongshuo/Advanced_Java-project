
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import org.example.config.SimulationConfig;
import org.example.model.ParkingSpot.SpotStatus;

final class ParkingLifecycleSimulator {

    void process(
            Connection connection,
            SimulationRunner.Run run,
            SimulationRunner.Event event)
            throws SQLException {

        Session session = readSession(
                connection, run.id(), event.reference());

        long at = event.at();

        switch (event.type()) {

            case PARK -> {

                var random = new SplittableRandom(
                        run.seed()
                                ^ event.reference()
                                ^ 0x57A91L);

                String actualSpotId = session.spotId();

                boolean wrongParking = false;

                if (SimulationConfig.shouldGenerateAnomaly(
                        AnomalyType.WRONG_PARKING, random)) {

                    String alternative = chooseWrongSpot(
                            connection,
                            session.spotId(),
                            random);

                    if (alternative != null
                            && changeSpot(
                            connection,
                            alternative,
                            SpotStatus.AVAILABLE,
                            SpotStatus.OCCUPIED)) {

                        requireSpotTransition(
                                connection,
                                session.spotId(),
                                SpotStatus.PENDING,
                                SpotStatus.AVAILABLE);

                        actualSpotId = alternative;
                        wrongParking = true;
                    }
                }

                if (!wrongParking) {

                    requireSpotTransition(
                            connection,
                            session.spotId(),
                            SpotStatus.PENDING,
                            SpotStatus.OCCUPIED);
                }

                try (var query =
                             connection.prepareStatement("""
                        UPDATE parking_simulation.sim_session
                        SET state = 'PARKED',
                            parked_at = ?,
                            actual_spot_id = ?,
                            wrong_parking = ?
                        WHERE session_id = ?
                        AND state = 'PENDING'
                        """)) {

                    query.setLong(1, at);
                    query.setString(2, actualSpotId);
                    query.setBoolean(3, wrongParking);
                    query.setLong(4, session.id());

                    if (query.executeUpdate() != 1) {
                        throw new SQLException(
                                "Unexpected parking session state");
                    }
                }

                // Generate actual parking duration
                var overstayRandom = new SplittableRandom(
                        run.seed()
                                ^ event.reference()
                                ^ 0xA817L);

                long actualDuration =
                        SimulationConfig.generateActualParkingDuration(
                                overstayRandom,
                                session.expectedSeconds());

                SimulationRunner.enqueue(
                        connection,
                        run.id(),
                        Math.addExact(at, actualDuration),
                        SimulationRunner.EventType.LEAVE_SPOT,
                        event.reference());
            }


            case LEAVE_SPOT -> {

                update(connection, """
            UPDATE parking_simulation.sim_session
            SET state = 'LEFT_SPOT',
                left_spot_at = ?,
                billable_seconds = ? - parked_at
            WHERE session_id = ?
            AND state = 'PARKED'
            AND parked_at IS NOT NULL
            """,
                        at, at, session.id());

                requireSpotTransition(
                        connection,
                        session.actualSpotId(),
                        SpotStatus.OCCUPIED,
                        SpotStatus.AVAILABLE);

                // Generate exit travel duration
                var random = new SplittableRandom(
                        run.seed()
                                ^ event.reference()
                                ^ 0xE817L);

                long exitDelay =
                        SimulationConfig.generateExitTravelTime(random);

                SimulationRunner.enqueue(
                        connection,
                        run.id(),
                        Math.addExact(at, exitDelay),
                        SimulationRunner.EventType.EXIT,
                        event.reference());
            }


            case EXIT -> update(connection, """
                    UPDATE parking_simulation.sim_session
                    SET state = 'EXITED',
                        exited_at = ?
                    WHERE session_id = ?
                    AND state = 'LEFT_SPOT'
                    """,
                    at, session.id());

            case ARRIVAL ->
                    throw new IllegalArgumentException(
                            "Arrival is not a parking lifecycle event");
        }
    }

    private static String chooseWrongSpot(
            Connection connection,
            String assignedSpotId,
            SplittableRandom random)
            throws SQLException {

        List<String> availableSpots = new ArrayList<>();

        try (var query = connection.prepareStatement("""
                SELECT spot_id
                FROM mia_parking_spot
                WHERE status = 'AVAILABLE'
                AND spot_id <> ?
                ORDER BY spot_id
                """)) {

            query.setString(1, assignedSpotId);

            try (var rows = query.executeQuery()) {

                while (rows.next()) {
                    availableSpots.add(rows.getString(1));
                }
            }
        }

        if (availableSpots.isEmpty()) {
            return null;
        }

        return availableSpots.get(
                random.nextInt(availableSpots.size()));
    }

    static boolean changeSpot(
            Connection connection,
            String spotId,
            SpotStatus expected,
            SpotStatus next)
            throws SQLException {

        try (var update = connection.prepareStatement("""
                UPDATE mia_parking_spot
                SET status = ?
                WHERE spot_id = ?
                AND status = ?
                """)) {

            update.setString(1, next.name());
            update.setString(2, spotId);
            update.setString(3, expected.name());

            return update.executeUpdate() == 1;
        }
    }

    private static void requireSpotTransition(
            Connection connection,
            String spotId,
            SpotStatus expected,
            SpotStatus next)
            throws SQLException {

        if (!changeSpot(
                connection, spotId, expected, next)) {

            throw new SQLException(
                    "Unexpected parking status for "
                            + spotId
                            + "; lifecycle event remains pending");
        }
    }

    private static Session readSession(
            Connection connection,
            long runId,
            long arrivalNumber)
            throws SQLException {

        try (var query = connection.prepareStatement("""
                SELECT session_id,
                       spot_id,
                       COALESCE(actual_spot_id, spot_id),
                       expected_seconds
                FROM parking_simulation.sim_session
                WHERE run_id = ?
                AND arrival_number = ?
                """)) {

            query.setLong(1, runId);
            query.setLong(2, arrivalNumber);

            try (var rows = query.executeQuery()) {

                if (!rows.next()) {
                    throw new SQLException(
                            "Missing parking session for arrival "
                                    + arrivalNumber);
                }

                return new Session(
                        rows.getLong(1),
                        rows.getString(2),
                        rows.getString(3),
                        rows.getLong(4));
            }
        }
    }

    private static void update(
            Connection connection,
            String sql,
            long... values)
            throws SQLException {

        try (var query = connection.prepareStatement(sql)) {

            for (int index = 0;
                 index < values.length;
                 index++) {

                query.setLong(index + 1, values[index]);
            }

            if (query.executeUpdate() != 1) {
                throw new SQLException(
                        "Unexpected parking session state");
            }
        }
    }

    private record Session(
            long id,
            String spotId,
            String actualSpotId,
            long expectedSeconds) {
    }
}
