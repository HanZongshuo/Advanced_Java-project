/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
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
import java.util.Set;
import org.example.billing.BillingSchema;
import org.example.billing.BillingService;
import org.example.billing.TariffPolicy;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.User.UserType;
import org.example.device.EntryGate;
import org.example.device.ExitGate;
import org.example.device.ParkingSpotDevice;

public final class SimulationRunner {
    private static final long SEED = 20_261_201L;
    private static final int SECONDS_PER_DAY = 86_400;
    private final EntryGate entryGate;
    private final ParkingSpotDevice spotDevice;
    private final ExitGate exitGate;

    public SimulationRunner(EntryGate entryGate, ParkingSpotDevice spotDevice, ExitGate exitGate) {
        this.entryGate = entryGate;
        this.spotDevice = spotDevice;
        this.exitGate = exitGate;
    }

    public void run(Connection connection, AirportConfiguration airport, int maxEvents)
            throws IOException, SQLException {
        Playback playback = open(connection, airport);
        int processed = playback.process(null, maxEvents);
        System.out.printf("Simulation run %d (%s): %d events committed, virtual time %s.%n",
                playback.run.id(), airport.airportId(), processed, Instant.ofEpochSecond(playback.clock));
    }

    public Playback open(Connection connection, AirportConfiguration airport) throws IOException, SQLException {
        return open(connection, airport, false);
    }

    public Playback open(Connection connection, AirportConfiguration airport, boolean newRun)
            throws IOException, SQLException {
        initializeSchema(connection);
        BillingService billing = new BillingService(TariffPolicy.loadDefault());
        lockLayout(connection, airport.airportId());
        if (newRun) allowMultipleRuns(connection);
        connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        connection.setAutoCommit(false);
        try {
            Run previous = latest(connection, airport.airportId());
            if (newRun && previous != null) {
                saveBaseline(connection, previous.id());
                restoreLayout(connection, previous.id());
            }
            boolean created = newRun || previous == null;
            Run run = created ? createRun(connection, airport.airportId()) : previous;
            saveBaseline(connection, run.id());
            if (created && org.example.maintenance.MaintenanceSchema.enabled())
                org.example.maintenance.MaintenanceService.prepareRun(connection, run.id(), previous == null ? null : previous.id(), run.virtualAt());
            ScenarioSettings settings = ScenarioStore.frozen(connection, airport, run.id());
            if (settings == null) {
                settings = created ? ScenarioStore.draft(connection, airport) : ScenarioSettings.defaults(airport);
                ScenarioStore.freeze(connection, run.id(), settings);
            }
            Reservations.seed(connection, run);
            ZoneOccupancyAlerts.update(connection, run.id(), run.virtualAt(), airport.settings().occupancyWarningPercent());
            var arrivals = new ArrivalSimulator(connection, run.id(), airport, settings);
            ArrivalPlan.initialize(connection, run, arrivals);
            if (org.example.settlement.AutomaticSettlement.enabled())
                org.example.settlement.AutomaticSettlement.initializeRun(connection, run.id(), run.virtualAt());
            if (org.example.security.SecuritySchema.enabled()) org.example.security.SecurityService.sync(connection, run.id(), run.virtualAt());
            connection.commit();
            return new Playback(connection, airport, run, billing, arrivals, settings, entryGate, spotDevice, exitGate, !created);
        } catch (IOException | SQLException | RuntimeException error) {
            rollback(connection, error);
            throw error;
        }
    }

    public static final class Playback implements AutoCloseable {
        private final Connection connection;
        private final AirportConfiguration airport;
        private final Run run;
        private final ArrivalSimulator arrivals;
        private final SpotAllocator allocator;
        private final ParkingLifecycleSimulator lifecycle;
        private final ScenarioSettings settings;
        private long clock;
        private final EntryGate entryGate;
        private final boolean restoredFromBackup;


        private Playback(Connection connection,
                         AirportConfiguration airport,
                         Run run,
                         BillingService billing,
                         ArrivalSimulator arrivals,
                         ScenarioSettings settings,
                         EntryGate entryGate,
                         ParkingSpotDevice spotDevice,
                         ExitGate exitGate,
                         boolean restoredFromBackup) {
            this.connection = connection;
            this.airport = airport;
            this.run = run;
            clock = run.virtualAt();
            this.arrivals = arrivals;
            this.settings = settings;
            this.entryGate = entryGate;
            this.restoredFromBackup = restoredFromBackup;

            allocator = new SpotAllocator(airport);
            lifecycle = new ParkingLifecycleSimulator(
                    billing, settings, airport, spotDevice, exitGate);
        }

        public void closeLane(String lane, long reopensAt) throws SQLException {
            if (!airport.lanes().containsKey(lane)) throw new IllegalArgumentException("Unknown parking lane " + lane);
            try {
                LaneClosures.close(connection, run.id(), lane, clock, reopensAt);
                connection.commit();
            } catch (SQLException | RuntimeException error) {
                rollback(connection, error);
                throw error;
            }
        }
        public boolean isRestoredFromBackup() {
            return restoredFromBackup;
        }
        public void step() throws SQLException {
            process(null, 1);
        }

        public void advance(long seconds) throws SQLException {
            if (seconds < 1) {
                throw new IllegalArgumentException("The virtual clock must advance by at least one second");
            }
            process(Math.addExact(clock, seconds), Integer.MAX_VALUE);
        }

        private int process(Long limit, int maxEvents) throws SQLException {
            int processed = 0;
            try {
                while (processed < maxEvents) {
                    if (org.example.maintenance.MaintenanceSchema.enabled() || org.example.settlement.AutomaticSettlement.enabled() || org.example.security.SecuritySchema.enabled())
                        clock = org.example.maintenance.SimulatedDeviceEvents.lockClock(connection, run.id());
                    Event event = nextEvent(connection, run.id());
                    var fault = org.example.maintenance.MaintenanceSchema.enabled()
                            ? org.example.maintenance.SimulatedDeviceEvents.next(connection, run.id()) : null;
                    var collection = org.example.settlement.AutomaticSettlement.enabled()
                            ? org.example.settlement.AutomaticSettlement.next(connection, run.id()) : null;
                    long collectionAt = collection == null ? Long.MAX_VALUE : Math.max(clock, collection.dueAt());
                    if (fault != null && (event == null || fault.at() <= event.at())
                            && fault.at() <= collectionAt && (limit == null || fault.at() <= limit)) {
                        if (fault.at() < clock) throw new SQLException("Pending device event predates the simulation clock");
                        org.example.maintenance.MaintenanceService.processFault(connection, run.id(), fault);
                        writeClock(connection, run.id(), fault.at()); connection.commit(); clock = fault.at(); processed++; continue;
                    }
                    if (collection != null && (event == null || collectionAt <= event.at())
                            && (limit == null || collectionAt <= limit)) {
                        org.example.settlement.AutomaticSettlement.process(connection, run.id(), collectionAt, collection.id());
                        writeClock(connection, run.id(), collectionAt); connection.commit(); clock = collectionAt; processed++; continue;
                    }
                    if (event == null) {
                        Long reopening = LaneClosures.nextReopening(connection, run.id(), clock);
                        if (fault != null) reopening = reopening == null ? fault.at() : Math.min(reopening, fault.at());
                        if (collection != null) reopening = reopening == null ? collectionAt : Math.min(reopening, collectionAt);
                        if (reopening == null) { connection.commit(); break; }
                        long until = limit == null ? reopening : Math.min(limit, reopening);
                        if (until <= clock) { connection.commit(); break; }
                        writeClock(connection, run.id(), until);
                        connection.commit();
                        clock = until;
                        if (until == reopening) processed++;
                        continue;
                    }
                    if (limit != null && event.at() > limit) {
                        if (limit > clock) {
                            writeClock(connection, run.id(), limit);
                            connection.commit();
                            clock = limit;
                        }
                        connection.commit();
                        break;
                    }
                    if (event.at() < clock) {
                        throw new SQLException("Pending event predates the simulation clock");
                    }
                    if (event.type() == EventType.ARRIVAL && postpone(connection, run, event, settings)) {
                        writeClock(connection, run.id(), event.at());
                    } else {
                        boolean completed = true;
                        if (event.type() == EventType.ARRIVAL) {
                            arrive(connection, run, event, arrivals, allocator, settings,entryGate, airport);
                        } else {
                            completed = lifecycle.process(connection, run, event);
                        }
                        if (event.type() == EventType.ARRIVAL || event.type() == EventType.LEAVE_SPOT
                                || event.type() == EventType.PARK || event.type() == EventType.RELOCATE) {
                            ZoneOccupancyAlerts.update(connection, run.id(), event.at(),
                                    airport.settings().occupancyWarningPercent());
                        }
                        if (org.example.security.SecuritySchema.enabled()) org.example.security.SecurityService.sync(connection, run.id(), event.at());
                        if (completed) checkpoint(connection, run.id(), event);
                        else writeClock(connection, run.id(), event.at());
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

    private static void saveBaseline(Connection connection, long runId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM parking_simulation.sim_spot_baseline WHERE run_id = ? LIMIT 1
                """)) {
            query.setLong(1, runId);
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    return;
                }
            }
        }
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_spot_baseline (run_id, spot_id, status)
                SELECT ?, p.spot_id, IF(previous.spot_id IS NULL, p.status, 'AVAILABLE')
                FROM mia_parking_spot p
                LEFT JOIN (SELECT DISTINCT spot_id FROM parking_simulation.sim_session
                           WHERE run_id = ? AND spot_id IS NOT NULL) previous ON previous.spot_id = p.spot_id
                """)) {
            insert.setLong(1, runId);
            insert.setLong(2, runId);
            insert.executeUpdate();
        }
    }

    public static void initializeSchema(Connection connection) throws IOException, SQLException {
        createSchema(connection);
        BillingSchema.initialize(connection);
        if (org.example.security.SecuritySchema.enabled()) org.example.security.SecuritySchema.initialize(connection);
        if (org.example.security.AccessibilitySchema.enabled()) org.example.security.AccessibilitySchema.initialize(connection);
        if (org.example.maintenance.MaintenanceSchema.enabled()) org.example.maintenance.MaintenanceSchema.initialize(connection);
        if (org.example.settlement.AirportExitIntegration.enabled()) org.example.settlement.SettlementSchema.initialize(connection);
    }

    static void createSchema(Connection connection) throws IOException, SQLException {
        try (InputStream input = SimulationRunner.class.getResourceAsStream("/simulation-schema.sql")) {
            if (input == null) {
                throw new IOException("Missing simulation-schema.sql");
            }
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            try (var statement = connection.createStatement()) {
                for (String command : sql.split(";")) {
                    if (!command.isBlank()) {
                        statement.execute(command);
                    }
                }
            }
        }
    }

    private static void lockLayout(Connection connection, String airportId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT GET_LOCK(SHA2(CONCAT('parking_simulation:', DATABASE(), ':', ?), 256), 0)
                """)) {
            query.setString(1, airportId);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getInt(1) != 1) {
                    throw new SQLException("A simulator is already using this airport layout");
                }
            }
        }
    }

    private static Run latest(Connection connection, String airportId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT run_id, seed, virtual_at, arrival_end_at
                FROM parking_simulation.sim_run WHERE layout_database = DATABASE() AND airport_id = ?
                ORDER BY run_id DESC LIMIT 1
                """)) {
            query.setString(1, airportId);
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    return new Run(rows.getLong(1), rows.getLong(2), rows.getLong(3), rows.getLong(4));
                }
            }
        }
        return null;
    }

    private static Run createRun(Connection connection, String airportId) throws SQLException {
        long id;
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_run (layout_database, airport_id, seed, virtual_at, arrival_end_at)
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
                FROM parking_simulation.sim_flight WHERE run_id = ?
                """)) {
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                rows.next();
                start = Math.floorDiv(rows.getLong(1), SECONDS_PER_DAY) * SECONDS_PER_DAY;
                end = rows.getLong(2);
            }
        }
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_run SET virtual_at = ?, arrival_end_at = ? WHERE run_id = ?
                """)) {
            update.setLong(1, start);
            update.setLong(2, end);
            update.setLong(3, id);
            update.executeUpdate();
        }
        enqueue(connection, id, start, EventType.ARRIVAL, 1);
        return new Run(id, SEED, start, end);
    }

    private static void allowMultipleRuns(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                SELECT NON_UNIQUE FROM information_schema.statistics
                WHERE table_schema='parking_simulation' AND table_name='sim_run' AND index_name='layout_run'
                    AND seq_in_index=1
                """)) {
            if (!rows.next() || rows.getBoolean(1)) return;
        }
        throw new SQLException("Legacy sim_run index: run scripts/migrate-multiple-runs.sql as database administrator once.");
    }

    private static void restoreLayout(Connection connection, long runId) throws SQLException {
        try (var reset = connection.prepareStatement("""
                UPDATE mia_parking_spot p JOIN parking_simulation.sim_spot_baseline b ON b.spot_id=p.spot_id
                SET p.status=b.status WHERE b.run_id=?
                """)) {
            reset.setLong(1, runId);
            reset.executeUpdate();
        }
    }

    private static void snapshotDrivers(Connection connection, long id) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_driver
                    (run_id, license_plate, user_id, identity_ref, category, identity_active, vehicle_type,
                     subscription_number, valid_from_utc, valid_until_utc, subscription_active)
                SELECT ?, v.license_plate, u.user_id, u.identity_ref, u.category, u.active, v.vehicle_type,
                       s.subscription_number, s.valid_from_utc, s.valid_until_utc, COALESCE(s.active, FALSE)
                FROM parking_users.registered_vehicle v
                JOIN parking_users.user_profile u ON u.user_id = v.user_id
                LEFT JOIN parking_users.subscription s ON s.user_id = u.user_id
                """)) {
            insert.setLong(1, id);
            if (insert.executeUpdate() == 0) {
                throw new SQLException("Seed parking_users before running the simulation");
            }
        }
    }

    private static void snapshotFlights(Connection connection, long id, String airportId) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_flight
                    (run_id, flight_number, direction, scheduled_at, airline_code, terminal_id, remote_airport_code)
                SELECT ?, f.flight_number, f.direction,
                       TIMESTAMPDIFF(SECOND, '1970-01-01 00:00:00', f.scheduled_at_utc),
                       f.airline_code, t.terminal_id, f.remote_airport_code
                FROM parking_flights.flight_template f
                CROSS JOIN (SELECT COUNT(*) AS total FROM mia_terminal) counts
                JOIN (SELECT terminal_id, ROW_NUMBER() OVER (ORDER BY terminal_id) - 1 AS slot
                      FROM mia_terminal) t ON t.slot = MOD(f.terminal_slot, counts.total)
                WHERE f.remote_airport_code <> ?
                ORDER BY f.scheduled_at_utc, f.flight_number, f.direction
                """)) {
            insert.setLong(1, id);
            insert.setString(2, airportId);
            if (insert.executeUpdate() == 0) {
                throw new SQLException("No shared flight templates could be mapped to this airport");
            }
        }
    }

    private static Event nextEvent(Connection connection, long runId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT event_id, executes_at, event_type, reference_number FROM (
                    (SELECT event_id, executes_at, event_type, reference_number, 0 AS priority
                     FROM parking_simulation.sim_event WHERE run_id = ? AND processed = FALSE
                     ORDER BY executes_at, event_id LIMIT 1)
                    UNION ALL
                    (SELECT event_id, executes_at, event_type, reference_number, 1 AS priority
                     FROM parking_simulation.sim_compliance_event WHERE run_id = ? AND processed = FALSE
                     ORDER BY executes_at, event_id LIMIT 1)
                ) AS pending ORDER BY executes_at, priority, event_id LIMIT 1
                """)) {
            query.setLong(1, runId);
            query.setLong(2, runId);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new Event(rows.getLong(1), rows.getLong(2),
                        EventType.valueOf(rows.getString(3)), rows.getLong(4)) : null;
            }
        }
    }

    static void enqueue(Connection connection, long runId, long at, EventType type, long reference)
            throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO %s (run_id, executes_at, event_type, reference_number)
                VALUES (?, ?, ?, ?)
                """.formatted(type.table()))) {
            insert.setLong(1, runId);
            insert.setLong(2, at);
            insert.setString(3, type.name());
            insert.setLong(4, reference);
            insert.executeUpdate();
        }
    }

    private static void arrive(Connection connection, Run run, Event event, ArrivalSimulator arrivals,
            SpotAllocator allocator, ScenarioSettings settings,EntryGate entryGate, AirportConfiguration airport) throws SQLException {
        long at = event.at();
        long number = event.reference();
        var holds = Reservations.active(connection, run.id(), at);
        Reservations.Hold booking = number < 0 ? holds.values().stream()
                .filter(hold -> hold.id() == -number).findFirst()
                .orElseThrow(() -> new SQLException("Missing hold for a scheduled parking reservation")) : null;
        var planned = ArrivalPlan.read(connection, arrivals, run.id(), number, at);
        if (planned == null) throw new SQLException("Missing planned arrival " + number);
        var reading = entryGate.capture(ArrivalSimulator.plannedReading(number, planned.request()));
        ArrivalSimulator.Request request = planned.request();
        String rejection;
        try {
            request = arrivals.resolve(connection, run.id(), at, reading, planned.request());
            rejection = rejectionReason(connection, run.id(), request);
        } catch (IllegalArgumentException invalidInput) {
            rejection = invalidInput.getMessage();
        }

        SpotAllocator.Recommendation recommendation = null;
        if (rejection == null && booking != null && !booking.plate().equals(request.driver().plate())) {
            rejection = "RESERVATION_PLATE_MISMATCH";
        }
        String plate = request.driver().plate();
        if (rejection == null && booking == null
                && holds.values().stream().anyMatch(hold -> hold.plate().equals(plate))) {
            rejection = "VEHICLE_HAS_PENDING_RESERVATION";
        }
        if (rejection == null) {
            recommendation = reserve(connection, run.id(), allocator, request, at, holds.keySet(),
                    booking == null ? null : booking.spotId(), LaneClosures.active(connection, run.id(), at).keySet());
            if (recommendation == null) {
                rejection = "NO_ELIGIBLE_SPACE";
            }
        }
        saveRequest(connection, run.id(), number, at, request, recommendation, rejection);
        if (recommendation != null) {
            entryGate.open(reading.gateId());
            try {
                if (!entryGate.isOpen(reading.gateId())) throw new SQLException("Entry gate did not open");
            } finally {
                entryGate.close(reading.gateId());
            }
        }
        recordEntry(connection, run.id(), number, at, reading, recommendation != null);
        if (booking != null) {
            Reservations.close(connection, run.id(), booking.id(), at, recommendation != null);
            if (org.example.maintenance.MaintenanceSchema.enabled() && recommendation != null && !recommendation.spotId().equals(booking.spotId())) {
                try (var q = connection.prepareStatement("SELECT session_id FROM parking_simulation.sim_session WHERE run_id=? AND arrival_number=?")) {
                    q.setLong(1, run.id()); q.setLong(2, number);
                    try (var rows = q.executeQuery()) {
                        if (rows.next()) org.example.maintenance.MaintenanceService.recordReroute(connection, run.id(), at, booking.spotId(), rows.getLong(1), recommendation.spotId());
                    }
                }
            }
        } else {
            long next = planned.at() + request.nextArrivalDelay();
            if (next <= run.arrivalEndAt()) {
                ArrivalPlan.fill(connection, run, arrivals, number + 1, next);
                enqueue(connection, run.id(), Math.max(at, next), EventType.ARRIVAL, number + 1);
            }
        }
        if (recommendation != null) {
            double distance = airport.walkingDistanceMeters(recommendation.spotId(),
                    request.flight().terminalId()).orElse(300);
            double occupancy = travelOccupancy(connection);
            int travel = entryTravelSeconds(distance, occupancy, settings, run.seed(), number);
            int timeout = TravelTimeCalculator.timeoutSeconds(distance, occupancy);
            enqueue(connection, run.id(), at + timeout, EventType.CHECK_ENTRY, number);
            enqueue(connection, run.id(), at + travel, EventType.PARK, number);
        }
    }

    private static void recordEntry(Connection connection, long run, long number, long at,
            EntryGate.Reading reading, boolean admitted) throws SQLException {
        var input = reading.request();
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_entry_gate (session_id,gate_id,observed_plate,crossed_at,
                        departure_flight,arrival_flight,destination_terminal,airline_code,supplied_subscription)
                SELECT session_id,?,?,?,?,?,?,?,? FROM parking_simulation.sim_session WHERE run_id=? AND arrival_number=?
                """)) {
            insert.setString(1, reading.gateId());
            insert.setString(2, input.vehicle().licensePlate());
            insert.setObject(3, admitted ? at : null, Types.BIGINT);
            insert.setString(4, input.departureFlightNumber());
            insert.setString(5, input.arrivalFlightNumber());
            insert.setString(6, input.terminalId());
            insert.setString(7, input.airlineCode());
            insert.setString(8, input.subscriptionNumber());
            insert.setLong(9, run);
            insert.setLong(10, number);
            insert.executeUpdate();
        }
    }

    static int entryTravelSeconds(double distance, double occupancy, ScenarioSettings settings,
            long seed, long arrivalNumber) {
        boolean delayed = settings.occurs(seed, arrivalNumber, 7, settings.entryDelay());
        int travel = TravelTimeCalculator.travelSeconds(distance, occupancy, delayed,
                seed ^ (arrivalNumber * 0x9E3779B97F4A7C15L));
        return delayed ? Math.max(travel, TravelTimeCalculator.timeoutSeconds(distance, occupancy) + 1) : travel;
    }

    static double travelOccupancy(Connection connection) throws SQLException {
        try (var query = connection.createStatement(); var rows = query.executeQuery("""
                SELECT COUNT(*), SUM(CASE WHEN status IN ('PENDING','OCCUPIED','UNAUTHORIZED','BOOKED')
                    THEN 1 ELSE 0 END) FROM mia_parking_spot
                """)) {
            if (!rows.next() || rows.getLong(1) == 0) return 0.0;
            return rows.getLong(2) / (double) rows.getLong(1);
        }
    }

    private static boolean postpone(Connection connection, Run run, Event event, ScenarioSettings settings)
            throws SQLException {
        if (event.reference() < 0) return false;
        try (var query = connection.prepareStatement("""
                SELECT COUNT(*) FROM parking_simulation.sim_session
                WHERE run_id=? AND state IN ('PENDING', 'PARKED', 'LEFT_SPOT')
                """)) {
            query.setLong(1, run.id());
            try (var rows = query.executeQuery()) {
                rows.next();
                if (rows.getLong(1) < settings.maxConcurrent()) return false;
            }
        }
        long retry = event.at() + settings.minArrival();
        try (var query = connection.prepareStatement("""
                SELECT MIN(executes_at) FROM parking_simulation.sim_event
                WHERE run_id=? AND NOT processed AND event_type<>'ARRIVAL'
                """)) {
            query.setLong(1, run.id());
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    Long movement = rows.getObject(1, Long.class);
                    if (movement != null) retry = Math.max(event.at() + 1, movement);
                }
            }
        }
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_event SET executes_at=? WHERE event_id=? AND NOT processed
                """)) {
            update.setLong(1, retry);
            update.setLong(2, event.id());
            if (update.executeUpdate() != 1) throw new SQLException("Could not postpone planned arrival");
        }
        return true;
    }

    static String rejectionReason(Connection connection, long runId, ArrivalSimulator.Request request)
            throws SQLException {
        var driver = request.driver();
        if (!driver.identityActive()) {
            return "IDENTITY_INACTIVE";
        }
        if (driver.category() == UserType.PROFESSIONAL_TRANSPORT_OPERATOR && !request.subscriptionValid()) {
            return "PROFESSIONAL_SUBSCRIPTION_REQUIRED";
        }
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM parking_simulation.sim_session
                WHERE run_id = ? AND plate = ? AND state IN ('PENDING', 'PARKED', 'LEFT_SPOT') LIMIT 1
                """)) {
            query.setLong(1, runId);
            query.setString(2, driver.plate());
            try (var rows = query.executeQuery()) {
                return rows.next() ? "VEHICLE_ALREADY_INSIDE" : null;
            }
        }
    }

    private static SpotAllocator.Recommendation reserve(Connection connection, long run, SpotAllocator allocator,
            ArrivalSimulator.Request request, long time, Set<String> holds, String bookedSpot, Set<String> closedLanes)
            throws SQLException {
        for (int attempt = 0; attempt < 3; attempt++) {
            Map<String, SpotStatus> states = new HashMap<>();
            try (var query = connection.createStatement();
                    var rows = query.executeQuery("SELECT spot_id, status FROM mia_parking_spot")) {
                while (rows.next()) {
                    states.put(rows.getString(1), SpotStatus.valueOf(rows.getString(2)));
                }
            }
            for (String spot : holds) {
                if (!spot.equals(bookedSpot)) {
                    states.replace(spot, SpotStatus.AVAILABLE, SpotStatus.BOOKED);
                }
            }
            if (org.example.maintenance.MaintenanceSchema.enabled() && bookedSpot != null && states.get(bookedSpot) == SpotStatus.UNAVAILABLE)
                bookedSpot = null;
            boolean accessibleAuthorized=org.example.security.AccessibilityService.authorized(connection,run,request.driver().id(),request.driver().plate(),time);
            var recommendation = allocator.recommend(request, time, states, bookedSpot, closedLanes,accessibleAuthorized);
            if (recommendation == null || ParkingLifecycleSimulator.changeSpot(connection, recommendation.spotId(),
                    SpotStatus.AVAILABLE, SpotStatus.PENDING)) {
                return recommendation;
            }
        }
        throw new SQLException("Parking allocation changed concurrently; arrival remains pending");
    }

    private static void saveRequest(Connection connection, long runId, long number, long at,
            ArrivalSimulator.Request request, SpotAllocator.Recommendation recommendation, String rejection)
            throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_session (run_id, arrival_number, arrived_at, user_id,
                    identity_ref, identity_verified, user_category, subscription_number, subscription_valid,
                    plate, vehicle_type, width_cm, length_cm, height_cm, electric, charging_required,
                    accessible_required, expected_seconds, flight_id, terminal_id, spot_id,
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
            insert.setString(11, request.vehicleType().name());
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
            insert.setString(23, recommendation == null ? "REJECTED" : "PENDING");
            insert.setString(24, rejection);
            insert.executeUpdate();
        }
    }

    static void retryExit(Connection connection, Event event) throws SQLException {
        try (var update = connection.prepareStatement("UPDATE parking_simulation.sim_event SET executes_at=? WHERE event_id=? AND NOT processed AND event_type='EXIT'")) {
            update.setLong(1, Math.addExact(event.at(), 30)); update.setLong(2, event.id());
            if (update.executeUpdate() != 1) throw new SQLException("Exit retry event changed");
        }
    }

    static void deferMovement(Connection connection, Event event, long at) throws SQLException {
        try (var update = connection.prepareStatement("UPDATE " + event.type().table() + " SET executes_at=? WHERE event_id=? AND NOT processed")) {
            update.setLong(1, at); update.setLong(2, event.id());
            if (update.executeUpdate() != 1) throw new SQLException("Movement event changed while rerouting");
        }
    }

    private static void checkpoint(Connection connection, long runId, Event event) throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE %s SET processed = TRUE WHERE event_id = ? AND processed = FALSE
                """.formatted(event.type().table()))) {
            update.setLong(1, event.id());
            if (update.executeUpdate() != 1) {
                throw new SQLException("Simulation event had already been processed");
            }
        }
        writeClock(connection, runId, event.at());
    }

    private static void writeClock(Connection connection, long runId, long clock) throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_run SET virtual_at = ? WHERE run_id = ?
                """)) {
            update.setLong(1, clock);
            update.setLong(2, runId);
            update.executeUpdate();
        }
    }

    enum EventType {
        ARRIVAL, PARK, LEAVE_SPOT, EXIT, CHECK_ENTRY, CHECK_EXIT, CHECK_OVERTIME, RELOCATE;

        String table() {
            return switch (this) {
                case ARRIVAL, PARK, LEAVE_SPOT, EXIT -> "parking_simulation.sim_event";
                case CHECK_ENTRY, CHECK_EXIT, CHECK_OVERTIME, RELOCATE -> "parking_simulation.sim_compliance_event";
            };
        }
    }

    record Run(long id, long seed, long virtualAt, long arrivalEndAt) {
    }

    record Event(long id, long at, EventType type, long reference) {
    }
}
