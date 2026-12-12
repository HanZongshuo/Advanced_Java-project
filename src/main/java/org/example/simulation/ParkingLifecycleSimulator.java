/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import org.example.billing.BillingService;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.ParkingViolation;
import org.example.simulation.SimulationRunner.EventType;
import org.example.device.ParkingSpotDevice;
import org.example.device.ExitGate;
import org.example.device.SimulatedExitGate;
import org.example.device.SimulatedParkingSpotDevice;

final class ParkingLifecycleSimulator {
    private final BillingService billing;
    private final ParkingSpotDevice spotDevice;
    private final ExitGate exitGate;
    private final ScenarioSettings settings;
    private final org.example.model.AirportConfiguration airport;

    ParkingLifecycleSimulator(BillingService billing) {
        this(billing, null);
    }

    ParkingLifecycleSimulator(BillingService billing,
                              ScenarioSettings settings) {
        this(billing, settings, null);
    }

    ParkingLifecycleSimulator(
            BillingService billing,
            ScenarioSettings settings,
            org.example.model.AirportConfiguration airport) {

        this(billing, settings, airport,
                new SimulatedParkingSpotDevice(), new SimulatedExitGate());
    }

    ParkingLifecycleSimulator(
            BillingService billing,
            ScenarioSettings settings,
            org.example.model.AirportConfiguration airport,
            ParkingSpotDevice spotDevice, ExitGate exitGate) {

        this.billing = billing;
        this.settings = settings;
        this.airport = airport;
        this.spotDevice = spotDevice;
        this.exitGate = exitGate;
    }

    boolean process(Connection connection, SimulationRunner.Run run, SimulationRunner.Event event) throws SQLException {
        Session session = readSession(connection, run.id(), event.reference());
        long at = event.at();
        long number = event.reference();
        if (org.example.maintenance.MaintenanceSchema.enabled() && (event.type() == EventType.PARK || event.type() == EventType.RELOCATE)
                && MaintenanceRerouting.redirect(connection, airport, run.id(), event, session.id(), session.spotId())) return false;
        switch (event.type()) {
            case PARK -> {
                String observedSpot = (settings == null ? ParkingEnforcement.demonstration(number, 23)
                        : settings.occurs(run.seed(), number, 23, settings.wrongParking()))
                        ? ParkingEnforcement.findWrongSpot(connection, run.id(), number, at) : null;
                var observation = spotDevice.detectArrival(
                        observedSpot == null ? session.spotId() : observedSpot,
                        session.plate());
                if (observation.occupied()) {
                    observeParking(connection, run, number, session, at,
                            observation.plate(), observation.spotId());
                }
            }
            case RELOCATE -> {
                String wrongSpot = ParkingEnforcement.activeWrongSpot(connection, run.id(), number);
                // A deterministic 20% of wrong-parking drivers evade the patrol.
                boolean evades = Math.floorMod(run.seed() ^ (number * 0x9E3779B97F4A7C15L), 5L) == 0;
                if (evades) {
                    var departure = spotDevice.detectDeparture(wrongSpot, session.plate());
                    confirmDeparture(departure, wrongSpot, session.plate());
                    requireSpotTransition(connection, run.id(), wrongSpot, SpotStatus.UNAUTHORIZED, SpotStatus.AVAILABLE);
                    if (!wrongSpot.equals(session.spotId())) {
                        requireSpotTransition(connection, run.id(), session.spotId(), SpotStatus.PENDING, SpotStatus.AVAILABLE);
                    }
                    update(connection, """
                            UPDATE parking_simulation.sim_session SET state = 'LEFT_SPOT',
                                parked_at = ?, left_spot_at = ?, billable_seconds = ?
                            WHERE session_id = ? AND state = 'PENDING'
                            """, at - ParkingEnforcement.RELOCATION_SECONDS, at,
                            ParkingEnforcement.RELOCATION_SECONDS, session.id());
                    finishCheck(connection, run.id(), number, EventType.CHECK_ENTRY, ParkingViolation.ENTRY_TIMEOUT, at);
                    // Keep the unauthorized-parking violation chargeable at exit.
                    billing.issue(connection, session.id(), at);
                    scheduleExit(connection, run, number, at, session, wrongSpot);
                    break;
                }
                requireSpotTransition(connection, run.id(), wrongSpot, SpotStatus.UNAUTHORIZED,
                        wrongSpot.equals(session.spotId()) ? SpotStatus.PENDING : SpotStatus.AVAILABLE);
                ParkingEnforcement.resolve(connection, run.id(), number, ParkingViolation.UNAUTHORIZED_PARKING, at);
                var observation = spotDevice.detectArrival(
                        session.spotId(), session.plate());
                if (observation.occupied()) {
                    observeParking(connection, run, number, session, at,
                            observation.plate(), observation.spotId());
                }
            }
            case LEAVE_SPOT -> {
                var observation = spotDevice.detectDeparture(
                        session.spotId(), session.plate());
                confirmDeparture(observation, session.spotId(), session.plate());
                update(connection, """
                        UPDATE parking_simulation.sim_session SET state = 'LEFT_SPOT', left_spot_at = ?,
                            billable_seconds = ? - parked_at
                        WHERE session_id = ? AND state = 'PARKED' AND parked_at IS NOT NULL
                        """, at, at, session.id());
                requireSpotTransition(connection, run.id(), session.spotId(), SpotStatus.OCCUPIED, SpotStatus.AVAILABLE);
                finishCheck(connection, run.id(), number, EventType.CHECK_OVERTIME, ParkingViolation.PARKING_OVERTIME, at);
                billing.issue(connection, session.id(), at);
                scheduleExit(connection, run, number, at, session, session.spotId());
            }
            case EXIT -> {
                // Reaching the exit camera ends travel timeout, even while the driver is paying.
                finishCheck(connection, run.id(), number, EventType.CHECK_EXIT, ParkingViolation.EXIT_TIMEOUT, at);
                if (org.example.settlement.AirportExitIntegration.enabled()) {
                    // A run saved before billing was installed may still have vehicles on their way to the exit.
                    billing.issue(connection, session.id(), at);
                    if (!org.example.settlement.AirportExitIntegration.attempt(connection, airport(connection, run.id()),
                            run.id(), at, session.id(),
                            new ExitGate.Reading(Math.floorMod(number, 2) == 0 ? "EXIT-2" : "EXIT-1", session.plate()),
                            exitGate)) {
                        SimulationRunner.retryExit(connection, event);
                        return false;
                    }
                }
                update(connection, """
                        UPDATE parking_simulation.sim_session SET state = 'EXITED', exited_at = ?
                        WHERE session_id = ? AND state = 'LEFT_SPOT'
                        """, at, session.id());
            }
            case CHECK_ENTRY -> reportIfState(connection, run.id(), number, session, at, "PENDING",
                    ParkingViolation.ENTRY_TIMEOUT, null);
            case CHECK_EXIT -> reportIfState(connection, run.id(), number, session, at, "LEFT_SPOT",
                    ParkingViolation.EXIT_TIMEOUT, null);
            case CHECK_OVERTIME -> reportIfState(connection, run.id(), number, session, at, "PARKED",
                    ParkingViolation.PARKING_OVERTIME, session.spotId());
            case ARRIVAL -> throw new IllegalArgumentException("Arrival is not a parking lifecycle event");
        }
        return true;
    }

    private static void confirmDeparture(ParkingSpotDevice.Observation observation, String spot, String plate)
            throws SQLException {
        if (observation.occupied() || !spot.equals(observation.spotId()) || !plate.equals(observation.plate())) {
            throw new SQLException("Departure has not been confirmed for the vehicle and parking spot");
        }
    }

    private void scheduleExit(Connection connection, SimulationRunner.Run run,
            long number, long at, Session session, String departureSpot) throws SQLException {
        double distance = airport == null ? 300 : airport.walkingDistanceMeters(
                departureSpot, session.terminalId()).orElse(300);
        double occupancy = SimulationRunner.travelOccupancy(connection);
        boolean delayed = settings == null ? ParkingEnforcement.demonstration(number, 13)
                : settings.occurs(run.seed(), number, 13, settings.exitDelay());
        int timeout = TravelTimeCalculator.timeoutSeconds(distance, occupancy);
        int travel = TravelTimeCalculator.travelSeconds(distance, occupancy, delayed,
                run.seed() ^ (number * 0x9E3779B97F4A7C15L) ^ 13L);
        if (delayed) travel = Math.max(travel, timeout + 1);
        SimulationRunner.enqueue(connection, run.id(), at + timeout, EventType.CHECK_EXIT, number);
        SimulationRunner.enqueue(connection, run.id(), at + travel, EventType.EXIT, number);
    }

    private static String airport(Connection connection, long run) throws SQLException {
        try (var query = connection.prepareStatement("SELECT airport_id FROM parking_simulation.sim_run WHERE run_id=? AND layout_database=DATABASE()")) {
            query.setLong(1, run);
            try (var rows = query.executeQuery()) { if (!rows.next()) throw new SQLException("Exit airport mismatch"); return rows.getString(1); }
        }
    }

    private void observeParking(Connection connection, SimulationRunner.Run run, long number, Session session, long at,
            String observedPlate, String observedSpot) throws SQLException {
        long runId = run.id();
        if (!session.plate().equals(observedPlate) || !session.spotId().equals(observedSpot)) {
            requireSpotTransition(connection, runId, observedSpot,
                    session.spotId().equals(observedSpot) ? SpotStatus.PENDING : SpotStatus.AVAILABLE,
                    SpotStatus.UNAUTHORIZED);
            ParkingEnforcement.record(connection, runId, number, ParkingViolation.UNAUTHORIZED_PARKING, at,
                    observedPlate, session.spotId(), observedSpot);
            SimulationRunner.enqueue(connection, runId, at + ParkingEnforcement.RELOCATION_SECONDS,
                    EventType.RELOCATE, number);
            return;
        }
        update(connection, """
                UPDATE parking_simulation.sim_session SET state = 'PARKED', parked_at = ?
                WHERE session_id = ? AND state = 'PENDING'
                """, at, session.id());
        requireSpotTransition(connection, runId, session.spotId(), SpotStatus.PENDING, SpotStatus.OCCUPIED);
        finishCheck(connection, runId, number, EventType.CHECK_ENTRY, ParkingViolation.ENTRY_TIMEOUT, at);
        long declaredEnd = at + session.expectedSeconds();
        SimulationRunner.enqueue(connection, runId, declaredEnd + 1, EventType.CHECK_OVERTIME, number);
        int extra = (settings == null ? ParkingEnforcement.demonstration(number, 19)
                : settings.occurs(run.seed(), number, 19, settings.overstay())) ? 900 : 0;
        SimulationRunner.enqueue(connection, runId, declaredEnd + extra, EventType.LEAVE_SPOT, number);
    }

    private static void finishCheck(Connection connection, long runId, long number, EventType check,
            ParkingViolation violation, long at) throws SQLException {
        ParkingEnforcement.cancel(connection, runId, number, check);
        ParkingEnforcement.resolve(connection, runId, number, violation, at);
    }

    private static void reportIfState(Connection connection, long runId, long number, Session session, long at,
            String state, ParkingViolation type, String observedSpot) throws SQLException {
        if (session.state().equals(state)) {
            ParkingEnforcement.record(connection, runId, number, type, at, session.plate(), session.spotId(), observedSpot);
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

    private static void requireSpotTransition(Connection connection, long run, String spotId, SpotStatus expected,
            SpotStatus next) throws SQLException {
        if (next == SpotStatus.AVAILABLE && org.example.maintenance.MaintenanceSchema.enabled()
                && org.example.maintenance.MaintenanceService.restricted(connection, run, spotId)) next = SpotStatus.UNAVAILABLE;
        if (!changeSpot(connection, spotId, expected, next)) {
            throw new SQLException("Unexpected parking status for " + spotId + "; lifecycle event remains pending");
        }
    }

    private static Session readSession(Connection connection, long runId, long arrivalNumber) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT session_id, spot_id, expected_seconds, plate, state, terminal_id FROM parking_simulation.sim_session
                WHERE run_id = ? AND arrival_number = ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, arrivalNumber);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Missing parking session for arrival " + arrivalNumber);
                }
                return new Session(rows.getLong(1), rows.getString(2), rows.getLong(3), rows.getString(4), rows.getString(5), rows.getString(6));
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

    private record Session(long id, String spotId, long expectedSeconds, String plate, String state, String terminalId) {
    }
}
