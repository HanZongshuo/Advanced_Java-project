/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.sql.Connection;
import java.sql.SQLException;
import org.example.application.ParkingEnforcementService.Check;
import org.example.billing.BillingService;
import org.example.device.ExitGate;
import org.example.device.ParkingSpotDevice;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.ParkingViolation;
import org.example.settlement.PaymentGateway;

/** Parking state and billing transitions. Timing and random scenarios belong to the caller. */
public final class ParkingLifecycleService {
    public enum Arrival { NOT_CONFIRMED, WRONG_BAY, PARKED }
    private final BillingService billing;
    private final ExitGate exitGate;
    private final PaymentGateway payments;
    private final org.example.application.port.ParkingStore.Factory stores;

    public ParkingLifecycleService(BillingService billing, ExitGate exitGate, PaymentGateway payments, org.example.application.port.ParkingStore.Factory stores) {
        this.billing = java.util.Objects.requireNonNull(billing);
        this.exitGate = java.util.Objects.requireNonNull(exitGate);
        this.payments = java.util.Objects.requireNonNull(payments);
        this.stores = java.util.Objects.requireNonNull(stores);
    }

    public Arrival observeParking(Connection c, long run, long number, Session session, long at,
            ParkingSpotDevice.Observation observation) throws SQLException {
        if (!observation.occupied()) return Arrival.NOT_CONFIRMED;
        String observedSpot = observation.spotId();
        if (!session.plate().equals(observation.plate()) || !session.spotId().equals(observedSpot)) {
            requireSpotTransition(c, run, observedSpot,
                    session.spotId().equals(observedSpot) ? SpotStatus.PENDING : SpotStatus.AVAILABLE,
                    SpotStatus.UNAUTHORIZED);
            ParkingEnforcementService.record(stores.open(c), run, number, ParkingViolation.UNAUTHORIZED_PARKING, at,
                    observation.plate(), session.spotId(), observedSpot);
            return Arrival.WRONG_BAY;
        }
        stores.open(c).parked(session.id(),at);
        requireSpotTransition(c, run, session.spotId(), SpotStatus.PENDING, SpotStatus.OCCUPIED);
        finishCheck(c, run, number, Check.CHECK_ENTRY, ParkingViolation.ENTRY_TIMEOUT, at);
        return Arrival.PARKED;
    }

    public void releaseWrongBay(Connection c, long run, long number, Session s, long at, String wrongSpot)
            throws SQLException {
        requireSpotTransition(c, run, wrongSpot, SpotStatus.UNAUTHORIZED,
                wrongSpot.equals(s.spotId()) ? SpotStatus.PENDING : SpotStatus.AVAILABLE);
        ParkingEnforcementService.resolve(stores.open(c), run, number, ParkingViolation.UNAUTHORIZED_PARKING, at);
    }

    public void departWrongBay(Connection c, long run, long number, Session s, long at, String wrongSpot,
            long occupiedSeconds, ParkingSpotDevice.Observation observation) throws SQLException {
        confirmDeparture(observation, wrongSpot, s.plate());
        requireSpotTransition(c, run, wrongSpot, SpotStatus.UNAUTHORIZED, SpotStatus.AVAILABLE);
        if (!wrongSpot.equals(s.spotId()))
            requireSpotTransition(c, run, s.spotId(), SpotStatus.PENDING, SpotStatus.AVAILABLE);
        stores.open(c).evaded(s.id(),at,occupiedSeconds);
        finishCheck(c, run, number, Check.CHECK_ENTRY, ParkingViolation.ENTRY_TIMEOUT, at);
        billing.issue(c, s.id(), at);
    }

    public void leaveSpot(Connection c, long run, long number, Session s, long at,
            ParkingSpotDevice.Observation observation) throws SQLException {
        confirmDeparture(observation, s.spotId(), s.plate());
        stores.open(c).left(s.id(),at);
        requireSpotTransition(c, run, s.spotId(), SpotStatus.OCCUPIED, SpotStatus.AVAILABLE);
        finishCheck(c, run, number, Check.CHECK_OVERTIME, ParkingViolation.PARKING_OVERTIME, at);
        billing.issue(c, s.id(), at);
    }

    public boolean exit(Connection c, long run, long number, Session s, long at, ExitGate.Reading reading)
            throws SQLException {
        finishCheck(c, run, number, Check.CHECK_EXIT, ParkingViolation.EXIT_TIMEOUT, at);
        if (org.example.settlement.AirportExitIntegration.enabled()) {
            billing.issue(c, s.id(), at);
            if (!org.example.settlement.AirportExitIntegration.attempt(c, stores.open(c).airport(run), run, at, s.id(), reading,
                    exitGate, payments)) return false;
        }
        stores.open(c).exited(s.id(),at);
        return true;
    }

    public void check(Connection c, long run, long number, Session s, long at, Check check) throws SQLException {
        switch (check) {
            case CHECK_ENTRY -> reportIfState(c, run, number, s, at, "PENDING", ParkingViolation.ENTRY_TIMEOUT, null);
            case CHECK_EXIT -> reportIfState(c, run, number, s, at, "LEFT_SPOT", ParkingViolation.EXIT_TIMEOUT, null);
            case CHECK_OVERTIME -> reportIfState(c, run, number, s, at, "PARKED", ParkingViolation.PARKING_OVERTIME, s.spotId());
        }
    }

    private static void confirmDeparture(ParkingSpotDevice.Observation observation, String spot, String plate)
            throws SQLException {
        if (observation.occupied() || !spot.equals(observation.spotId()) || !plate.equals(observation.plate())) {
            throw new SQLException("Departure has not been confirmed for the vehicle and parking spot");
        }
    }

    private void finishCheck(Connection connection, long runId, long number, Check check,
            ParkingViolation violation, long at) throws SQLException {
        ParkingEnforcementService.cancel(stores.open(connection), runId, number, check);
        ParkingEnforcementService.resolve(stores.open(connection), runId, number, violation, at);
    }

    private void reportIfState(Connection connection, long runId, long number, Session session, long at,
            String state, ParkingViolation type, String observedSpot) throws SQLException {
        if (session.state().equals(state)) {
            ParkingEnforcementService.record(stores.open(connection), runId, number, type, at, session.plate(), session.spotId(), observedSpot);
        }
    }

    private void requireSpotTransition(Connection c,long run,String spot,SpotStatus expected,SpotStatus next) throws SQLException {
        var store=stores.open(c);
        if(next==SpotStatus.AVAILABLE && store.restricted(run,spot)) next=SpotStatus.UNAVAILABLE;
        if(!store.changeSpot(spot,expected,next)) throw new SQLException("Unexpected parking status for "+spot+"; lifecycle event remains pending");
    }
    public record Session(long id, String spotId, long expectedSeconds, String plate, String state, String terminalId) { }
}
