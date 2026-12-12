/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.billing.BillingService;
import org.example.billing.TariffPolicy;
import org.example.device.EntryGate;
import org.example.device.ExitGate;
import org.example.device.ParkingSpotDevice.Observation;
import org.example.device.SimulatedEntryGate;
import org.example.integration.MiaIntegrationFixture;
import org.example.integration.SettlementTestData;
import org.example.model.AllocationRequest;
import org.example.model.AllocationRequest.Driver;
import org.example.model.AllocationRequest.FlightChoice;
import org.example.model.EntryRequest;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.User.UserType;
import org.example.model.Vehicle;
import org.example.model.Vehicle.VehicleType;
import org.example.settlement.PaymentGateway;
import org.example.settlement.Settlement.Status;

/** Direct service calls exercise core transitions without generating or processing simulation events. */
public final class CoreParkingIntegrationTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        var prepared = MiaIntegrationFixture.prepare(System.getenv("SETTLEMENT_TEST_URL"), System.getenv("SETTLEMENT_TEST_DATADIR"));
        var billing = new BillingService(TariffPolicy.loadDefault());
        try (var c = prepared.repository().openConnection()) {
            c.setAutoCommit(false);
            try {
                long run = SettlementTestData.run(c), at = SettlementTestData.now(c);
                String plate;
                try (var q = c.prepareStatement("""
                        SELECT d.license_plate FROM parking_simulation.sim_driver d
                        WHERE d.run_id=? AND d.category='OCCASIONAL' AND d.identity_active
                          AND NOT EXISTS(SELECT 1 FROM parking_simulation.sim_session s WHERE s.run_id=d.run_id
                              AND s.plate=d.license_plate AND s.state IN ('PENDING','PARKED','LEFT_SPOT'))
                        ORDER BY d.license_plate LIMIT 1
                        """)) {
                    q.setLong(1, run);
                    try (var r = q.executeQuery()) { if (!r.next()) throw new AssertionError("No test driver"); plate = r.getString(1); }
                }
                long flight;
                try (var q = c.prepareStatement("SELECT MIN(flight_id) FROM parking_simulation.sim_flight WHERE run_id=?")) {
                    q.setLong(1, run); try (var r = q.executeQuery()) { r.next(); flight = r.getLong(1); }
                }
                String terminal = prepared.airport().terminals().keySet().iterator().next();
                var driver = new Driver("fallback", "fallback", UserType.OCCASIONAL, true, plate, VehicleType.CAR,
                        null, Long.MIN_VALUE, Long.MIN_VALUE, false);
                var dimensions = new Dimensions(180, 450, 160);
                var fallback = new AllocationRequest(driver, dimensions,
                        new FlightChoice(flight, terminal, false, at, null, null, null), false, false, false, false, 125);
                var input = new EntryRequest(new Vehicle(plate, VehicleType.CAR), null, null, terminal, null,
                        null, Duration.ofSeconds(125), false, false);
                long number = scalar(c, "SELECT LEAST(COALESCE(MIN(arrival_number),0),-2000000)-1 FROM parking_simulation.sim_session WHERE run_id=" + run);
                var gate = new SimulatedEntryGate();
                var admission = new ParkingEntryService(prepared.airport(), gate, org.example.persistence.JdbcParkingStore::new).admit(c, run, number, at,
                        new EntryGate.Reading("CORE-IN", input, dimensions, false), fallback, Map.of(), null, Set.of());
                check(admission.recommendation() != null && admission.rejection() == null, "observed entry allocated directly");
                check(!gate.isOpen("CORE-IN"), "entry barrier closed after crossing");
                var core = new ParkingLifecycleService(billing, prepared.repository().runtime().exitGate(),
                        prepared.repository().runtime().payments(), org.example.persistence.JdbcParkingStore::new);
                var session = new org.example.persistence.JdbcParkingStore(c).session( run, number);
                check(core.observeParking(c, run, number, session, at + 60,
                        new Observation(session.spotId(), plate, true)) == ParkingLifecycleService.Arrival.PARKED,
                        "observed arrival starts parking independently of the event simulator");
                session = new org.example.persistence.JdbcParkingStore(c).session( run, number);
                boolean denied = false;
                try { core.leaveSpot(c, run, number, session, at + 185, new Observation(session.spotId(), "OTHER-PLATE", false)); }
                catch (SQLException expected) { denied = true; }
                check(denied && new org.example.persistence.JdbcParkingStore(c).session( run, number).state().equals("PARKED"),
                        "unconfirmed departure cannot vacate the bay");
                core.leaveSpot(c, run, number, session, at + 185, new Observation(session.spotId(), plate, false));
                check(scalar(c, "SELECT billable_seconds FROM parking_simulation.sim_session WHERE session_id=" + session.id()) == 125,
                        "only time between bay arrival and departure is billed");
                check(scalar(c, "SELECT COUNT(*) FROM parking_simulation.billing_invoice WHERE session_id=" + session.id()) == 1,
                        "direct departure issues exactly one invoice");
            } finally { c.rollback(); }
        }

        var charges = new AtomicInteger();
        var opens = new AtomicInteger();
        var captures = new AtomicInteger();
        PaymentGateway payments = request -> {
            charges.incrementAndGet();
            return new PaymentGateway.Response(Status.SUCCESS, "CUSTOM-" + request.idempotencyKey(), "External test provider approved");
        };
        ExitGate gate = new ExitGate() {
            private boolean open;
            @Override public Reading capture(Reading expected) {
                return captures.getAndIncrement() == 0 ? new Reading(expected.gateId(), "WRONG-PLATE") : expected;
            }
            @Override public void open(String id) { opens.incrementAndGet(); open = true; }
            @Override public void close(String id) { open = false; }
            @Override public boolean isOpen(String id) { return open; }
        };
        try (var c = prepared.repository().openConnection()) {
            String token = UUID.randomUUID().toString().substring(0, 8), plate = "CORE-" + token;
            long id = MiaIntegrationFixture.sample(c, prepared.airport(), "CORE-U-" + token, plate,
                    UserType.SUBSCRIBER, 7200, true, 12);
            c.setAutoCommit(false);
            try {
                long run = SettlementTestData.run(c), at = SettlementTestData.now(c);
                long number = scalar(c, "SELECT arrival_number FROM parking_simulation.sim_session WHERE session_id=" + id);
                var core = new ParkingLifecycleService(billing, gate, payments, org.example.persistence.JdbcParkingStore::new);
                var session = new org.example.persistence.JdbcParkingStore(c).session( run, number);
                check(!core.exit(c, run, number, session, at, new ExitGate.Reading("CORE-OUT", plate)),
                        "wrong camera plate cannot release a vehicle");
                check(charges.get() == 0 && opens.get() == 0, "plate mismatch cannot charge or open gate");
                check(core.exit(c, run, number, session, at + 30, new ExitGate.Reading("CORE-OUT", plate)),
                        "injected payment provider and exit gate complete an actual exit");
                check(charges.get() == 1 && opens.get() == 1, "automatic collection uses the injected provider once");
                check(new org.example.persistence.JdbcParkingStore(c).session( run, number).state().equals("EXITED"), "source session is marked exited");
            } finally { c.rollback(); }
        }
        System.out.println("PASS independent parking services and custom adapters: " + checks + " assertions");
    }

    private static long scalar(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var r = q.executeQuery(sql)) { r.next(); return r.getLong(1); }
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
