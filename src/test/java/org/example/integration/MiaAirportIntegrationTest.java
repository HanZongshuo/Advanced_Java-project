/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.integration;

import org.example.simulation.demo.PaymentOutcome;

import org.example.simulation.demo.DemoSettlementService;

import static org.example.settlement.Settlement.*;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.example.persistence.SimulationView.Departure;
import org.example.persistence.SimulationView.ExitFlow;
import org.example.model.User.UserType;
import org.example.settlement.*;

/** Exercises the actual airport event runner, on a separately owned integration-it database. */
public final class MiaAirportIntegrationTest {
    private static MiaIntegrationFixture.Prepared prepared;
    private static DemoSettlementService service;
    private static int sequence, scenarios, assertions;
    private static final String PREFIX = UUID.randomUUID().toString().substring(0, 7);
    private record Fixture(long id, String user) { }

    public static void main(String[] args) throws Exception {
        String url = System.getenv("SETTLEMENT_TEST_URL"), directory = System.getenv("SETTLEMENT_TEST_DATADIR");
        if (directory == null || !java.nio.file.Path.of(directory).endsWith(java.nio.file.Path.of("target", "integration-it", "data")))
            throw new IllegalStateException("An explicit isolated integration-it directory is required");
        prepared = MiaIntegrationFixture.prepare(url, directory);
        try (var playback = prepared.repository().openPlayback(prepared.airport(), true)) { }
        prepared = MiaIntegrationFixture.prepare(url, directory);
        check(prepared.airport().airportId().equals("MIA") && prepared.airport().spots().size() == 10_000,
                "integration uses the normal MIA layout");
        service = new DemoSettlementService(prepared.repository()::openConnection, prepared.airport().airportId(), new org.example.simulation.demo.SimulatedPaymentGateway());
        test("actual EXIT waits on unpaid/declined invoice, then records source and gate passage once", MiaAirportIntegrationTest::ordinary);
        test("subscription parking debit and digital fine both required by actual EXIT", MiaAirportIntegrationTest::subscription);
        test("staff source departure accrues monthly parking and successful batch collects it", MiaAirportIntegrationTest::staff);
        test("staff immediate fine blocks departure until paid", MiaAirportIntegrationTest::staffFine);
        test("covered professional passes; unknown over-limit invoice stays inside", MiaAirportIntegrationTest::professional);
        test("waiting at payment terminal does not become a travel-to-exit timeout", MiaAirportIntegrationTest::waitingTimeout);
        test("source update failure rolls back gate passage and checkpoint; reopen retries safely", MiaAirportIntegrationTest::rollback);
        test("payment concurrent with airport event converges to one charge and one passage", MiaAirportIntegrationTest::concurrent);
        test("saved departure without an invoice receives one at exit", MiaAirportIntegrationTest::savedDeparture);
        test("observed exit gate is logged only after successful opening", MiaAirportIntegrationTest::gateDriver);
        System.out.println("PASS MIA airport integration: " + scenarios + " scenarios / " + assertions + " assertions");
    }
    private static void gateDriver() throws Exception {
        Fixture fixture = fixture(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 7200, true);
        var allowOpen = new java.util.concurrent.atomic.AtomicBoolean();
        var exitGate = new org.example.device.ExitGate() {
            @Override public Reading capture(Reading expected) {
                return expected.plate().equals(fixture.user()) ? new Reading("TEST-WEST", expected.plate()) : expected;
            }
            @Override public void open(String gateId) { }
            @Override public void close(String gateId) { }
            @Override public boolean isOpen(String gateId) {
                return !gateId.equals("TEST-WEST") || allowOpen.get();
            }
        };
        String url = System.getenv("SETTLEMENT_TEST_URL").replace("/?", "/mia_parking?");
        var repository = new org.example.persistence.MysqlAirportRepository(url, "root", "",
                new org.example.bootstrap.RuntimeProfile(new org.example.device.SimulatedEntryGate(),
                        new org.example.device.SimulatedParkingSpotDevice(), exitGate, new org.example.simulation.demo.SimulatedPaymentGateway(),
                        new org.example.simulation.demo.SimulatedDeviceGateway(), org.example.time.SimulationClock::new));
        try (var playback = repository.openPlayback(prepared.airport())) {
            try {
                playback.advance(1);
                throw new AssertionError("Expected a gate opening failure");
            } catch (java.sql.SQLException expected) {
                check(expected.getMessage().contains("Exit gate did not open"), "failure came from the gate driver");
            }
        }
        check(count("settlement_exit", fixture.id()) == 0 && state(fixture.id()).equals("LEFT_SPOT"),
                "failed gate cannot record a physical passage");
        allowOpen.set(true);
        try (var playback = repository.openPlayback(prepared.airport())) { playback.advance(1); }
        var exit = departure(exitFlow(null).recent(), fixture);
        check(exit.gate().equals("TEST-WEST") && count("settlement_exit", fixture.id()) == 1,
                "retry records passage once at the gate reported by the device");
    }

    private static void savedDeparture() throws Exception {
        Fixture f = fixture(UserType.OCCASIONAL, 7200, false);
        try (var c = prepared.repository().openConnection();
             var q = c.prepareStatement("DELETE FROM parking_simulation.billing_invoice WHERE session_id=?")) {
            q.setLong(1, f.id());
            check(q.executeUpdate() == 1, "fixture simulates data from before invoice issuance");
        }
        advance(1);
        check(state(f.id()).equals("LEFT_SPOT"), "restored departure waits for payment");
        check(service.quote(f.id()).digitalDue().equals(amount("20.00")), "invoice uses the saved parking interval");
        check(pay(f, PaymentOutcome.APPROVE).status() == Status.SUCCESS, "restored invoice can be paid");
        advance(30);
        check(state(f.id()).equals("EXITED") && count("settlement_exit", f.id()) == 1, "restored departure exits once");
    }

    private static Fixture fixture(UserType type, long seconds, boolean subscription) throws Exception {
        String user = "INT-" + PREFIX + "-" + (++sequence);
        try (var c = prepared.repository().openConnection()) {
            return new Fixture(MiaIntegrationFixture.sample(c, prepared.airport(), user, user, type, seconds, subscription, sequence), user);
        }
    }
    private static String key() { return UUID.randomUUID().toString(); }
    private static BigDecimal amount(String value) { return new BigDecimal(value); }
    private static void advance(long seconds) throws Exception {
        try (var playback = prepared.repository().openPlayback(prepared.airport())) { playback.advance(seconds); }
    }
    private static String state(long id) throws Exception {
        try (var c = prepared.repository().openConnection(); var q = c.prepareStatement("SELECT state FROM parking_simulation.sim_session WHERE session_id=?")) {
            q.setLong(1, id); try (var r = q.executeQuery()) { r.next(); return r.getString(1); }
        }
    }
    private static long count(String table, long id) throws Exception {
        try (var c = prepared.repository().openConnection(); var q = c.prepareStatement("SELECT COUNT(*) FROM parking_simulation." + table + " WHERE session_id=?")) {
            q.setLong(1, id); try (var r = q.executeQuery()) { r.next(); return r.getLong(1); }
        }
    }
    private static void check(boolean condition, String message) { assertions++; if (!condition) throw new AssertionError(message); }
    @FunctionalInterface private interface Test { void run() throws Exception; }
    private static void test(String name, Test test) throws Exception { test.run(); scenarios++; System.out.println("PASS " + name); }
    private static Result pay(Fixture f, PaymentOutcome response) throws Exception {
        return service.payDigital(key(), f.id(), service.quote(f.id()).digitalDue(), Method.BANK_CARD, response);
    }
    private static void fine(Fixture f, String amount) throws Exception {
        try (var c = prepared.repository().openConnection()) { SettlementTestData.fine(c, f.id(), "PARKING_OVERTIME", amount(amount), "CNY", false); }
    }
    private static ExitFlow exitFlow(Long at) throws SQLException {
        return prepared.repository().readSimulationView(prepared.airport().airportId(), at).exitFlow();
    }

    private static Departure departure(List<Departure> departures, Fixture fixture) {
        return departures.stream().filter(d -> d.sessionId() == fixture.id()).findFirst().orElseThrow();
    }

    private static void ordinary() throws Exception {
        Fixture f = fixture(UserType.OCCASIONAL, 7200, false);
        long beforeGate;
        try (var c = prepared.repository().openConnection()) { beforeGate = SettlementTestData.now(c); }
        Departure driving = departure(exitFlow(null).enRoute(), f);
        check(driving.gateArrivedAt() == null && driving.exitAt() > beforeGate, "departing vehicle starts in transit");
        advance(1);
        Departure waiting = departure(exitFlow(null).waiting(), f);
        check(waiting.gateArrivedAt() == beforeGate + 1 && waiting.reason().contains("Digital payment"),
                "exit display shows exact gate arrival and payment hold");
        check(state(f.id()).equals("LEFT_SPOT") && count("settlement_exit", f.id()) == 0, "unpaid driver not exited");
        check(count("settlement_airport_gate", f.id()) == 1, "actual gate arrival persisted");
        check(pay(f, PaymentOutcome.DECLINE).status() == Status.DECLINED, "decline recorded"); advance(30);
        check(state(f.id()).equals("LEFT_SPOT"), "decline cannot exit");
        String key = key(); Result paid = service.payDigital(key, f.id(), amount("20.00"), Method.BANK_CARD, PaymentOutcome.APPROVE);
        check(paid.status() == Status.SUCCESS, "payment succeeded");
        check(service.payDigital(key, f.id(), amount("20.00"), Method.BANK_CARD, PaymentOutcome.APPROVE).equals(paid), "same request receipt reused");
        advance(30);
        check(state(f.id()).equals("EXITED") && count("settlement_exit", f.id()) == 1, "source and gate both exited");
        Departure passed = departure(exitFlow(null).recent(), f);
        check(passed.exitAt() > waiting.gateArrivedAt() && passed.gateArrivedAt().equals(waiting.gateArrivedAt()),
                "exit display preserves the complete drive and wait timeline");
        check(departure(exitFlow(beforeGate).enRoute(), f).exitAt() == waiting.gateArrivedAt(),
                "historical transit does not use the later retry time");
        check(departure(exitFlow(waiting.gateArrivedAt()).waiting(), f).sessionId() == f.id(),
                "replay preserves the historical exit queue after payment");
        try (var c = prepared.repository().openConnection(); var q = c.prepareStatement("""
                SELECT e.processed,s.exited_at=x.passed_at FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_event e ON e.run_id=s.run_id AND e.reference_number=s.arrival_number AND e.event_type='EXIT'
                JOIN parking_simulation.settlement_exit x ON x.session_id=s.session_id WHERE s.session_id=?
                """)) {
            q.setLong(1, f.id()); try (var r = q.executeQuery()) { r.next(); check(r.getBoolean(1) && r.getBoolean(2), "checkpoint and passage timestamp consistent"); }
        }
        advance(1); check(count("settlement_exit", f.id()) == 1, "later events do not duplicate passage");
    }
    private static void subscription() throws Exception {
        Fixture f = fixture(UserType.SUBSCRIBER, 7200, true); fine(f, "5.00"); advance(1);
        check(state(f.id()).equals("LEFT_SPOT") && service.quote(f.id()).automaticDue().signum() == 0, "subscription parking automatically collected; fine still due");
        advance(30);
        check(state(f.id()).equals("LEFT_SPOT"), "automatic parking debit does not settle digital fine");
        pay(f, PaymentOutcome.APPROVE); advance(30);
        check(state(f.id()).equals("EXITED"), "both components cleared at actual EXIT");
    }
    private static void staff() throws Exception {
        long id;
        try (var c = prepared.repository().openConnection(); var q = c.createStatement();
             var r = q.executeQuery("SELECT session_id FROM parking_simulation.sim_session WHERE run_id=" + SettlementTestData.run(c) + " AND plate='MIA-TEST-003'")) { r.next(); id = r.getLong(1); }
        check(state(id).equals("EXITED"), "staff exits on accrued monthly account");
        var quote = service.quote(id); check(quote.monthlyPosted() && quote.monthlyPaid(), "closed previous month automatically collected");
        Result batch = service.debitMonth(key(), quote.userId(), quote.billingMonth(), quote.currency(), PaymentOutcome.APPROVE);
        check(batch.status() == Status.NOTHING_DUE && service.quote(id).monthlyPaid(), "manual replay does not collect the month twice");
        var queries = new SettlementQueries(prepared.repository()::openConnection, "MIA");
        String receipt;
        try (var c = prepared.repository().openConnection(); var q = c.prepareStatement("SELECT paid_operation FROM parking_simulation.settlement_monthly_entry WHERE session_id=?")) {
            q.setLong(1, id); try (var r = q.executeQuery()) { r.next(); receipt = r.getString(1); }
        }
        check(queries.receipt(receipt).orElseThrow().items().stream().anyMatch(i -> i.session() == id), "integrated monthly receipt links invoice");
    }
    private static void staffFine() throws Exception {
        Fixture f = fixture(UserType.AIRLINE_STAFF, 7200, false); fine(f, "5.00"); advance(1);
        check(state(f.id()).equals("LEFT_SPOT") && service.quote(f.id()).monthlyPosted(), "staff accrues parking but fine blocks exit");
        pay(f, PaymentOutcome.APPROVE); advance(30);
        check(state(f.id()).equals("EXITED") && !service.quote(f.id()).monthlyPaid(), "staff fine collected; current-month parking waits for month end");
    }
    private static void professional() throws Exception {
        Fixture covered = fixture(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 7200, true);
        Fixture review = fixture(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86401, true); advance(1);
        check(state(covered.id()).equals("EXITED"), "covered transport passes without extra payment");
        check(state(review.id()).equals("LEFT_SPOT") && count("settlement_exit", review.id()) == 0, "unknown amount blocks actual departure");
    }
    private static void waitingTimeout() throws Exception {
        Fixture f = fixture(UserType.OCCASIONAL, 7200, false);
        try (var c = prepared.repository().openConnection(); var q = c.prepareStatement("""
                INSERT INTO parking_simulation.sim_compliance_event(run_id,executes_at,event_type,reference_number)
                SELECT run_id,?,'CHECK_EXIT',arrival_number FROM parking_simulation.sim_session WHERE session_id=?
                """)) { q.setLong(1, SettlementTestData.now(c) + 2); q.setLong(2, f.id()); q.executeUpdate(); }
        advance(3);
        try (var c = prepared.repository().openConnection(); var q = c.prepareStatement("""
                SELECT COUNT(*) FROM parking_simulation.sim_violation v JOIN parking_simulation.sim_session s
                ON s.run_id=v.run_id AND s.arrival_number=v.arrival_number WHERE s.session_id=? AND v.violation_type='EXIT_TIMEOUT'
                """)) { q.setLong(1, f.id()); try (var r = q.executeQuery()) { r.next(); check(r.getLong(1) == 0, "arrival at camera cancels travel timer while payment waits"); } }
        check(state(f.id()).equals("LEFT_SPOT"), "still waiting rather than bypassing payment");
    }
    private static void rollback() throws Exception {
        Fixture f = fixture(UserType.OCCASIONAL, 7200, false); pay(f, PaymentOutcome.APPROVE);
        try (var c = prepared.repository().openConnection(); var q = c.createStatement()) {
            q.execute("DROP TRIGGER IF EXISTS parking_simulation.integration_reject_source_exit");
            q.execute("CREATE TRIGGER parking_simulation.integration_reject_source_exit BEFORE UPDATE ON parking_simulation.sim_session FOR EACH ROW BEGIN IF NEW.session_id=" + f.id()
                    + " AND NEW.state='EXITED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Injected source exit failure'; END IF; END");
        }
        boolean failed = false;
        try { advance(1); } catch (SQLException expected) { failed = true; }
        finally { try (var c = prepared.repository().openConnection(); var q = c.createStatement()) { q.execute("DROP TRIGGER parking_simulation.integration_reject_source_exit"); } }
        check(failed, "source failure injected");
        check(state(f.id()).equals("LEFT_SPOT") && count("settlement_exit", f.id()) == 0 && count("settlement_gate_permit", f.id()) == 0, "source and both new gate records rolled back");
        check(service.quote(f.id()).digitalDue().signum() == 0, "previously committed payment preserved");
        advance(1); check(state(f.id()).equals("EXITED") && count("settlement_exit", f.id()) == 1, "reopen event runner retries exactly once");
    }
    private static void concurrent() throws Exception {
        Fixture f = fixture(UserType.OCCASIONAL, 7200, false);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var payment = workers.submit(() -> pay(f, PaymentOutcome.APPROVE));
            var movement = workers.submit(() -> { advance(1); return true; });
            check(payment.get(30, TimeUnit.SECONDS).status() == Status.SUCCESS, "concurrent payment succeeds");
            movement.get(30, TimeUnit.SECONDS);
        }
        advance(30);
        check(state(f.id()).equals("EXITED") && count("settlement_exit", f.id()) == 1, "concurrent path gives one passage");
        check(count("billing_invoice", f.id()) == 1, "original invoice preserved");
    }
}
