/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import org.example.application.ParkingEnforcementService;
import org.example.application.ParkingEnforcementService.Check;
import org.example.application.ParkingLifecycleService;
import org.example.application.ParkingLifecycleService.Session;
import org.example.billing.BillingService;
import org.example.device.ParkingSpotDevice;
import org.example.device.ExitGate;
import org.example.settlement.PaymentGateway;
import org.example.simulation.SimulationRunner.EventType;

/** Chooses reproducible driver behaviour and schedules observations; business transitions live in the service. */
final class ParkingLifecycleSimulator {
    private final ParkingSpotDevice spotDevice;
    private final ScenarioSettings settings;
    private final org.example.model.AirportConfiguration airport;
    private final ParkingLifecycleService service;

    ParkingLifecycleSimulator(BillingService billing, ScenarioSettings settings,
            org.example.model.AirportConfiguration airport, ParkingSpotDevice spotDevice, ExitGate exitGate,
            PaymentGateway payments) {
        this.settings = settings;
        this.airport = airport;
        this.spotDevice = spotDevice;
        service = new ParkingLifecycleService(billing, exitGate, payments, org.example.persistence.JdbcParkingStore::new);
    }

    boolean process(Connection c, SimulationRunner.Run run, SimulationRunner.Event event) throws SQLException {
        Session session = new org.example.persistence.JdbcParkingStore(c).session( run.id(), event.reference());
        long at = event.at(), number = event.reference();
        if (org.example.maintenance.MaintenanceSchema.enabled() && (event.type() == EventType.PARK || event.type() == EventType.RELOCATE)
                && MaintenanceRerouting.redirect(c, airport, run.id(), event, session.id(), session.spotId())) return false;
        switch (event.type()) {
            case PARK -> {
                String wrongSpot = (settings == null ? ParkingEnforcement.demonstration(number, 23) : settings.occurs(run.seed(), number, 23, settings.wrongParking()))
                        ? ParkingEnforcement.findWrongSpot(c, run.id(), number, at) : null;
                planAfterArrival(c, run, number, session, at, service.observeParking(c, run.id(), number, session, at,
                        spotDevice.detectArrival(wrongSpot == null ? session.spotId() : wrongSpot, session.plate())));
            }
            case RELOCATE -> {
                String wrongSpot = ParkingEnforcementService.activeWrongSpot(new org.example.persistence.JdbcParkingStore(c), run.id(), number);
                boolean evades = Math.floorMod(run.seed() ^ (number * 0x9E3779B97F4A7C15L), 5L) == 0;
                if (evades) {
                    service.departWrongBay(c, run.id(), number, session, at, wrongSpot,
                            ParkingEnforcement.RELOCATION_SECONDS, spotDevice.detectDeparture(wrongSpot, session.plate()));
                    scheduleExit(c, run, number, at, session, wrongSpot);
                } else {
                    service.releaseWrongBay(c, run.id(), number, session, at, wrongSpot);
                    planAfterArrival(c, run, number, session, at, service.observeParking(c, run.id(), number, session, at,
                            spotDevice.detectArrival(session.spotId(), session.plate())));
                }
            }
            case LEAVE_SPOT -> {
                service.leaveSpot(c, run.id(), number, session, at, spotDevice.detectDeparture(session.spotId(), session.plate()));
                scheduleExit(c, run, number, at, session, session.spotId());
            }
            case EXIT -> {
                if (!service.exit(c, run.id(), number, session, at,
                        new ExitGate.Reading(Math.floorMod(number, 2) == 0 ? "EXIT-2" : "EXIT-1", session.plate()))) {
                    SimulationRunner.retryExit(c, event);
                    return false;
                }
            }
            case CHECK_ENTRY, CHECK_EXIT, CHECK_OVERTIME -> service.check(c, run.id(), number, session, at, Check.valueOf(event.type().name()));
            case ARRIVAL -> throw new IllegalArgumentException("Arrival is not a parking lifecycle event");
        }
        return true;
    }

    private void planAfterArrival(Connection c, SimulationRunner.Run run, long number, Session session, long at,
            ParkingLifecycleService.Arrival result) throws SQLException {
        if (result == ParkingLifecycleService.Arrival.WRONG_BAY) {
            SimulationRunner.enqueue(c, run.id(), at + ParkingEnforcement.RELOCATION_SECONDS, EventType.RELOCATE, number);
        } else if (result == ParkingLifecycleService.Arrival.PARKED) {
            long end = at + session.expectedSeconds();
            SimulationRunner.enqueue(c, run.id(), end + 1, EventType.CHECK_OVERTIME, number);
            int extra = (settings == null ? ParkingEnforcement.demonstration(number, 19) : settings.occurs(run.seed(), number, 19, settings.overstay())) ? 900 : 0;
            SimulationRunner.enqueue(c, run.id(), end + extra, EventType.LEAVE_SPOT, number);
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

}
