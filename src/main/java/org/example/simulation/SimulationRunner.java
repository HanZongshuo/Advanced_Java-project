
package org.example.simulation;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.example.model.AirportConfiguration;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.User.UserType;
import org.example.config.SimulationConfig;

/** Runs a bounded number of durable events using only the persisted simulation clock. */
public final class SimulationRunner {
    private static final long SEED = 20_261_201L;
    private static final int SECONDS_PER_DAY = 86_400;

    public void run(Connection connection, AirportConfiguration airport, int maxEvents)
            throws IOException, SQLException {
        Playback playback = open(connection, airport);
        int processed = playback.process(null, maxEvents);
        System.out.printf(
                "Simulation run %d (%s): %d events committed, virtual time %s.%n",
                playback.run.id(), airport.airportId(), processed,
                Instant.ofEpochSecond(playback.clock));
    }

    public Playback open(Connection connection, AirportConfiguration airport)
            throws IOException, SQLException {
        createSchema(connection);
        lockLayout(connection, airport.airportId());
        connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        connection.setAutoCommit(false);

        try {
            Run run = initialize(connection, airport.airportId());
            saveBaseline(connection, run.id());
            connection.commit();
            return new Playback(connection, airport, run);
        } catch (SQLException | RuntimeException error) {
            rollback(connection, error);
            throw error;
        }
    }

    public static final class Playback implements AutoCloseable {
        private final Connection connection;
        private final Run run;
        private final ArrivalSimulator arrivals;
        private final SpotAllocator allocator;
        private final ParkingLifecycleSimulator lifecycle =
                new ParkingLifecycleSimulator();
        private long clock;

        private Playback(
                Connection connection,
                AirportConfiguration airport,
                Run run) throws SQLException {
            this.connection = connection;
            this.run = run;
            clock = run.virtualAt();
            arrivals = new ArrivalSimulator(connection, run.id(), airport);
            allocator = new SpotAllocator(airport);
        }

        public void step() throws SQLException {
            process(null, 1);
        }

        public void advance(long seconds) throws SQLException {
            if (seconds < 1) {
                throw new IllegalArgumentException(
                        "The virtual clock must advance by at least one second");
            }
            process(Math.addExact(clock, seconds), Integer.MAX_VALUE);
        }

        private int process(Long limit, int maxEvents) throws SQLException {
            int processed = 0;

            try {
                while (processed < maxEvents) {
                    Event event = nextEvent(connection, run.id());

                    if (event == null || (limit != null && event.at() > limit)) {
                        if (event != null && limit > clock) {
                            writeClock(connection, run.id(), limit);
                            connection.commit();
                            clock = limit;
                        }
                        break;
                    }

                    if (event.at() < clock) {
                        throw new SQLException(
                                "Pending event predates the simulation clock");
                    }

                    boolean completed = true;

                    if (event.type() == EventType.ARRIVAL) {
                        completed = arrive(
                                connection,
                                run,
                                event,
                                arrivals,
                                allocator);
                    } else {
                        lifecycle.process(connection, run, event);
                    }

                    if (completed) {
                        checkpoint(connection, run.id(), event);
                    } else {
                        // The arrival was postponed.
                        // Keep the same logical event pending.
                        writeClock(connection, run.id(), event.at());
                    }

                    connection.commit();
                    clock = event.at();
                    processed++;
                }

                return processed;

            } catch (SQLException | RuntimeException error) {
                rollback(connection, error);
                throw error;
            }
        }

        @Override
        public void close() throws SQLException {
            connection.close();
        }
    }

    private static void rollback(Connection connection, Throwable error) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            error.addSuppressed(rollbackError);
        }
    }

    private static void saveBaseline(Connection connection, long runId)
            throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT 1
                FROM parking_simulation.sim_spot_baseline
                WHERE run_id = ?
                LIMIT 1
                """)) {
            query.setLong(1, runId);

            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    return;
                }
            }
        }

        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_spot_baseline
                    (run_id, spot_id, status)
                SELECT ?, p.spot_id,
                       IF(previous.spot_id IS NULL, p.status, 'AVAILABLE')
                FROM mia_parking_spot p
                LEFT JOIN (
                    SELECT DISTINCT spot_id
                    FROM parking_simulation.sim_session
                    WHERE run_id = ? AND spot_id IS NOT NULL
                ) previous ON previous.spot_id = p.spot_id
                """)) {
            insert.setLong(1, runId);
            insert.setLong(2, runId);
            insert.executeUpdate();
        }
    }

    private static void createSchema(Connection connection)
            throws IOException, SQLException {
        try (InputStream input =
                     SimulationRunner.class.getResourceAsStream(
                             "/simulation-schema.sql")) {

            if (input == null) {
                throw new IOException("Missing simulation-schema.sql");
            }

            String sql = new String(
                    input.readAllBytes(),
                    StandardCharsets.UTF_8);

            try (var statement = connection.createStatement()) {
                for (String command : sql.split(";")) {
                    if (!command.isBlank()) {
                        statement.execute(command);
                    }
                }
            }
        }
    }

    private static void lockLayout(
            Connection connection,
            String airportId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT GET_LOCK(
                    SHA2(CONCAT('parking_simulation:', DATABASE(), ':', ?), 256),
                    0)
                """)) {
            query.setString(1, airportId);

            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getInt(1) != 1) {
                    throw new SQLException(
                            "A simulator is already using this airport layout");
                }
            }
        }
    }

    private static Run initialize(
            Connection connection,
            String airportId) throws SQLException {

        try (var query = connection.prepareStatement("""
                SELECT run_id, seed, virtual_at, arrival_end_at
                FROM parking_simulation.sim_run
                WHERE layout_database = DATABASE()
                  AND airport_id = ?
                """)) {
            query.setString(1, airportId);

            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    return new Run(
                            rows.getLong(1),
                            rows.getLong(2),
                            rows.getLong(3),
                            rows.getLong(4));
                }
            }
        }

        long id;

        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_run
                    (layout_database, airport_id, seed, virtual_at, arrival_end_at)
                VALUES (DATABASE(), ?, ?, 0, 0)
                """, Statement.RETURN_GENERATED_KEYS)) {

            insert.setString(1, airportId);
            insert.setLong(2, SEED);
            insert.executeUpdate();

            try (var keys = insert.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("Could not create simulation run");
                }
                id = keys.getLong(1);
            }
        }

        snapshotDrivers(connection, id);
        snapshotFlights(connection, id, airportId);

        long start;
        long end;

        try (var query = connection.prepareStatement("""
                SELECT MIN(scheduled_at), MAX(scheduled_at)
                FROM parking_simulation.sim_flight
                WHERE run_id = ?
                """)) {
            query.setLong(1, id);

            try (var rows = query.executeQuery()) {
                rows.next();
                start = Math.floorDiv(
                        rows.getLong(1), SECONDS_PER_DAY) * SECONDS_PER_DAY;
                end = rows.getLong(2);
            }
        }

        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_run
                SET virtual_at = ?, arrival_end_at = ?
                WHERE run_id = ?
                """)) {
            update.setLong(1, start);
            update.setLong(2, end);
            update.setLong(3, id);
            update.executeUpdate();
        }

        enqueue(connection, id, start, EventType.ARRIVAL, 1);

        return new Run(id, SEED, start, end);
    }

    private static void snapshotDrivers(Connection connection, long id)
            throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_driver
                    (run_id, license_plate, user_id, identity_ref, category,
                     identity_active, vehicle_type, subscription_number,
                     valid_from_utc, valid_until_utc, subscription_active)
                SELECT ?, v.license_plate, u.user_id, u.identity_ref,
                       u.category, u.active, v.vehicle_type,
                       s.subscription_number, s.valid_from_utc,
                       s.valid_until_utc, COALESCE(s.active, FALSE)
                FROM parking_users.registered_vehicle v
                JOIN parking_users.user_profile u
                    ON u.user_id = v.user_id
                LEFT JOIN parking_users.subscription s
                    ON s.user_id = u.user_id
                """)) {
            insert.setLong(1, id);

            if (insert.executeUpdate() == 0) {
                throw new SQLException(
                        "Seed parking_users before running the simulation");
            }
        }
    }

    private static void snapshotFlights(
            Connection connection,
            long id,
            String airportId) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_flight
                    (run_id, flight_number, direction, scheduled_at,
                     airline_code, terminal_id, remote_airport_code)
                SELECT ?, f.flight_number, f.direction,
                       TIMESTAMPDIFF(
                           SECOND, '1970-01-01 00:00:00', f.scheduled_at_utc),
                       f.airline_code, t.terminal_id, f.remote_airport_code
                FROM parking_flights.flight_template f
                CROSS JOIN (
                    SELECT COUNT(*) AS total FROM mia_terminal
                ) counts
                JOIN (
                    SELECT terminal_id,
                           ROW_NUMBER() OVER (ORDER BY terminal_id) - 1 AS slot
                    FROM mia_terminal
                ) t ON t.slot = MOD(f.terminal_slot, counts.total)
                WHERE f.remote_airport_code <> ?
                ORDER BY f.scheduled_at_utc, f.flight_number, f.direction
                """)) {
            insert.setLong(1, id);
            insert.setString(2, airportId);

            if (insert.executeUpdate() == 0) {
                throw new SQLException(
                        "No shared flight templates could be mapped to this airport");
            }
        }
    }

    private static Event nextEvent(Connection connection, long runId)
            throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT event_id, executes_at, event_type, reference_number
                FROM parking_simulation.sim_event
                WHERE run_id = ? AND processed = FALSE
                ORDER BY executes_at, event_id
                LIMIT 1
                """)) {
            query.setLong(1, runId);

            try (var rows = query.executeQuery()) {
                return rows.next()
                        ? new Event(
                        rows.getLong(1),
                        rows.getLong(2),
                        EventType.valueOf(rows.getString(3)),
                        rows.getLong(4))
                        : null;
            }
        }
    }

    static void enqueue(
            Connection connection,
            long runId,
            long at,
            EventType type,
            long reference) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_event
                    (run_id, executes_at, event_type, reference_number)
                VALUES (?, ?, ?, ?)
                """)) {
            insert.setLong(1, runId);
            insert.setLong(2, at);
            insert.setString(3, type.name());
            insert.setLong(4, reference);
            insert.executeUpdate();
        }
    }

    /**
     * Processes one arrival.
     *
     * @return true when the event is complete; false when the same event was
     *         postponed and must remain pending in the event queue.
     */
    private static boolean arrive(
            Connection connection,
            Run run,
            Event event,
            ArrivalSimulator arrivals,
            SpotAllocator allocator) throws SQLException {

        long at = event.at();
        long number = event.reference();

        // Check the number of concurrent users.
        long activeUsers = countActiveUsers(connection, run.id());

        // If the limit is reached, postpone this existing event instead of
        // inserting another ARRIVAL event with the same logical identity.
        if (activeUsers >= SimulationConfig.MAX_CONCURRENT_USERS) {

            long retryAt = Math.addExact(
                    at, SimulationConfig.ARRIVAL_MIN_SECONDS);

            if (retryAt <= run.arrivalEndAt()) {
                try (var update = connection.prepareStatement("""
                        UPDATE parking_simulation.sim_event
                        SET executes_at = ?
                        WHERE event_id = ? AND processed = FALSE
                        """)) {

                    update.setLong(1, retryAt);
                    update.setLong(2, event.id());

                    if (update.executeUpdate() != 1) {
                        throw new SQLException(
                                "Could not postpone pending arrival event "
                                        + event.id());
                    }
                }

                return false;
            }

            // No further arrival can be scheduled within the simulation window.
            return true;
        }

        ArrivalSimulator.Request request = arrivals.generate(
                connection,
                run.id(),
                run.seed(),
                number,
                at);

        SpotAllocator.Recommendation recommendation = null;

        String rejection = rejectionReason(
                connection,
                run.id(),
                request);

        if (rejection == null) {
            recommendation = reserve(
                    connection,
                    allocator,
                    request,
                    at);

            if (recommendation == null) {
                rejection = "NO_ELIGIBLE_SPACE";
            }
        }

        saveRequest(
                connection,
                run.id(),
                number,
                at,
                request,
                recommendation,
                rejection);

        long next = at + request.nextArrivalDelay();

        if (next <= run.arrivalEndAt()) {
            enqueue(
                    connection,
                    run.id(),
                    next,
                    EventType.ARRIVAL,
                    number + 1);
        }

        if (recommendation != null) {
            enqueue(
                    connection,
                    run.id(),
                    at + request.parkDelay(),
                    EventType.PARK,
                    number);
        }

        return true;
    }

    private static String rejectionReason(
            Connection connection,
            long runId,
            ArrivalSimulator.Request request) throws SQLException {

        var driver = request.driver();

        if (!driver.identityActive()) {
            return "IDENTITY_INACTIVE";
        }

        if (driver.category() == UserType.PROFESSIONAL_TRANSPORT_OPERATOR
                && !request.subscriptionValid()) {
            return "PROFESSIONAL_SUBSCRIPTION_REQUIRED";
        }

        try (var query = connection.prepareStatement("""
                SELECT 1
                FROM parking_simulation.sim_session
                WHERE run_id = ? AND plate = ?
                  AND state IN ('PENDING', 'PARKED', 'LEFT_SPOT')
                LIMIT 1
                """)) {
            query.setLong(1, runId);
            query.setString(2, driver.plate());

            try (var rows = query.executeQuery()) {
                return rows.next() ? "VEHICLE_ALREADY_INSIDE" : null;
            }
        }
    }

    private static SpotAllocator.Recommendation reserve(
            Connection connection,
            SpotAllocator allocator,
            ArrivalSimulator.Request request,
            long time) throws SQLException {

        for (int attempt = 0; attempt < 3; attempt++) {
            Map<String, SpotStatus> states = new HashMap<>();

            try (var query = connection.createStatement();
                 var rows = query.executeQuery(
                         "SELECT spot_id, status FROM mia_parking_spot")) {
                while (rows.next()) {
                    states.put(
                            rows.getString(1),
                            SpotStatus.valueOf(rows.getString(2)));
                }
            }

            var recommendation = allocator.recommend(
                    request, time, states);

            if (recommendation == null
                    || ParkingLifecycleSimulator.changeSpot(
                    connection,
                    recommendation.spotId(),
                    SpotStatus.AVAILABLE,
                    SpotStatus.PENDING)) {
                return recommendation;
            }
        }

        throw new SQLException(
                "Parking allocation changed concurrently; arrival remains pending");
    }

    private static void saveRequest(
            Connection connection,
            long runId,
            long number,
            long at,
            ArrivalSimulator.Request request,
            SpotAllocator.Recommendation recommendation,
            String rejection) throws SQLException {

        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_session
                    (run_id, arrival_number, arrived_at, user_id,
                     identity_ref, identity_verified, user_category,
                     subscription_number, subscription_valid, plate,
                     vehicle_type, width_cm, length_cm, height_cm,
                     electric, charging_required, accessible_required,
                     expected_seconds, flight_id, terminal_id, spot_id,
                     recommendation_score, state, rejection_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {

            var driver = request.driver();

            insert.setLong(1, runId);
            insert.setLong(2, number);
            insert.setLong(3, at);
            insert.setString(4, driver.id());
            insert.setString(5, driver.identityRef());
            insert.setBoolean(6, driver.identityActive());
            insert.setString(7, driver.category().name());
            insert.setString(8, driver.subscriptionNumber());
            insert.setBoolean(9, request.subscriptionValid());
            insert.setString(10, driver.plate());
            insert.setString(11, driver.vehicleType().name());
            insert.setInt(12, request.size().widthCm());
            insert.setInt(13, request.size().lengthCm());
            insert.setInt(14, request.size().maxHeightCm());
            insert.setBoolean(15, request.electric());
            insert.setBoolean(16, request.charging());
            insert.setBoolean(17, request.accessible());
            insert.setLong(18, request.expectedSeconds());
            insert.setLong(19, request.flight().id());
            insert.setString(20, request.flight().terminalId());

            if (recommendation == null) {
                insert.setNull(21, Types.VARCHAR);
                insert.setNull(22, Types.DOUBLE);
            } else {
                insert.setString(21, recommendation.spotId());
                insert.setDouble(22, recommendation.score());
            }

            insert.setString(
                    23,
                    recommendation == null ? "REJECTED" : "PENDING");
            insert.setString(24, rejection);
            insert.executeUpdate();
        }
    }

    private static void checkpoint(
            Connection connection,
            long runId,
            Event event) throws SQLException {

        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_event
                SET processed = TRUE
                WHERE event_id = ? AND processed = FALSE
                """)) {

            update.setLong(1, event.id());

            if (update.executeUpdate() != 1) {
                throw new SQLException(
                        "Simulation event had already been processed");
            }
        }

        writeClock(connection, runId, event.at());
    }

    private static void writeClock(
            Connection connection,
            long runId,
            long clock) throws SQLException {

        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_run
                SET virtual_at = ?
                WHERE run_id = ?
                """)) {
            update.setLong(1, clock);
            update.setLong(2, runId);
            update.executeUpdate();
        }
    }

    enum EventType {
        ARRIVAL, PARK, LEAVE_SPOT, EXIT
    }

    record Run(
            long id,
            long seed,
            long virtualAt,
            long arrivalEndAt) {
    }

    record Event(
            long id,
            long at,
            EventType type,
            long reference) {
    }

    private static long countActiveUsers(
            Connection connection,
            long runId) throws SQLException {

        String sql = """
                SELECT COUNT(*)
                FROM parking_simulation.sim_session
                WHERE run_id = ?
                  AND state IN ('PENDING', 'PARKED', 'LEFT_SPOT')
                """;

        try (var query = connection.prepareStatement(sql)) {
            query.setLong(1, runId);

            try (var rows = query.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }
}
