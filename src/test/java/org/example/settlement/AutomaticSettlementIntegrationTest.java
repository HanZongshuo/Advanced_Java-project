/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import org.example.simulation.demo.DemoAutomaticSettlement;

import org.example.simulation.demo.AutomaticDemoPolicy;

import org.example.simulation.demo.PaymentOutcome;

import org.example.simulation.demo.DemoSettlementService;

import static org.example.settlement.Settlement.*;
import static org.example.simulation.demo.AutomaticDemoPolicy.Scenario.*;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.example.integration.MiaIntegrationFixture;
import org.example.model.User.UserType;
import org.example.integration.SettlementTestData;

/** Actual airport runner, durable bank attempts, month boundaries and forced JVM termination. */
public final class AutomaticSettlementIntegrationTest {
    private static MiaIntegrationFixture.Prepared prepared;
    private static DemoSettlementService service;
    private static DemoAutomaticSettlement automation;
    private static int scenarios, checks, sequence;
    private static final String PREFIX = UUID.randomUUID().toString().substring(0, 8);
    private record Fixture(long id, String user) { }
    public static void main(String[] args) throws Exception {
        String url = System.getenv("SETTLEMENT_TEST_URL"), directory = System.getenv("SETTLEMENT_TEST_DATADIR");
        if (directory == null || !Path.of(directory).endsWith(Path.of("target", "integration-it", "data"))) throw new IllegalStateException("An isolated integration-it server is required");
        prepared = MiaIntegrationFixture.prepare(url, directory);
        service = new DemoSettlementService(prepared.repository()::openConnection, "MIA", new org.example.simulation.demo.SimulatedPaymentGateway());
        automation = new DemoAutomaticSettlement(prepared.repository()::openConnection, "MIA");
        if (args.length == 2 && args[0].startsWith("--halt-")) { halt(args[0], Long.parseLong(args[1])); return; }
        try (var p = prepared.repository().openPlayback(prepared.airport(), true)) { }
        prepared = MiaIntegrationFixture.prepare(url, directory);
        test("subscription collected by actual EXIT without pressing a payment button", AutomaticSettlementIntegrationTest::subscription);
        test("automatic parking debit does not pay an immediate digital fine", AutomaticSettlementIntegrationTest::fines);
        test("declined subscription retries only at its persistent virtual deadline", () -> subscriptionRetry(DECLINE_ONCE, Status.DECLINED));
        test("bank error is retained and a later subscription retry succeeds", () -> subscriptionRetry(ERROR_ONCE, Status.ERROR));
        test("failure limit stops automatic attempts; operator retry resumes safely", AutomaticSettlementIntegrationTest::review);
        test("manual debit concurrent with airport automation collects once", AutomaticSettlementIntegrationTest::concurrentSubscription);
        test("invalid subscription, unknown amount and unverified identity cannot be auto-charged", AutomaticSettlementIntegrationTest::ineligible);
        test("source EXIT failure rolls back charge, job, receipt and passage together", AutomaticSettlementIntegrationTest::rollback);
        test("forced JVM termination before commit leaves automatic collection retryable", () -> crash(false));
        test("forced JVM termination after commit preserves one charge on airport recovery", () -> crash(true));
        test("staff batch is not early and collects exactly at the UTC month boundary", AutomaticSettlementIntegrationTest::monthBoundary);
        test("supplemental closed-month entry is charged without collecting old entries twice", AutomaticSettlementIntegrationTest::supplemental);
        test("monthly failure retries after an hour and retains both batch snapshots", AutomaticSettlementIntegrationTest::monthlyRetry);
        test("overdue monthly job catches up at current virtual time after restart", AutomaticSettlementIntegrationTest::catchup);
        test("manual and automatic monthly collection converge to one receipt", AutomaticSettlementIntegrationTest::concurrentMonth);
        test("inconsistent monthly ledger is held for review without charging", AutomaticSettlementIntegrationTest::inconsistent);
        test("read-only job views, policy persistence, airport and run isolation", AutomaticSettlementIntegrationTest::scope);
        System.out.println("PASS automatic settlement: " + scenarios + " scenarios / " + checks + " assertions");
    }
    @FunctionalInterface private interface Test { void run() throws Exception; }
    private static void test(String name, Test work) throws Exception { work.run(); scenarios++; System.out.println("PASS " + name); }
    private static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    private static String key() { return UUID.randomUUID().toString(); }
    private static Connection connect() throws SQLException { return prepared.repository().openConnection(); }
    private static long run() throws Exception { try (var c = connect()) { return SettlementTestData.run(c); } }
    private static long now() throws Exception { try (var c = connect()) { return SettlementTestData.now(c); } }
    private static Fixture fixture(UserType type, boolean valid) throws Exception { return fixture(type, valid, "A-" + PREFIX + "-" + (++sequence)); }
    private static Fixture fixture(UserType type, boolean valid, String user) throws Exception {
        try (var c = connect()) { return new Fixture(MiaIntegrationFixture.sample(c, prepared.airport(), user, "A-" + PREFIX + "-" + (++sequence), type, 7200, valid, sequence), user); }
    }
    private static void policy(AutomaticDemoPolicy.Scenario sub, AutomaticDemoPolicy.Scenario month) throws Exception { automation.scenarios(run(), sub, month); }
    private static void advance(long seconds) throws Exception { try (var p = prepared.repository().openPlayback(prepared.airport())) { p.advance(seconds); } }
    private static String state(Fixture f) throws Exception { return text("SELECT state FROM parking_simulation.sim_session WHERE session_id=?", f.id()); }
    private static DemoAutomaticSettlement.Job job(Fixture f) throws Exception { return automation.demoSnapshot().jobs().stream().filter(j -> j.session() != null && j.session() == f.id()).findFirst().orElseThrow(); }
    private static DemoAutomaticSettlement.Job monthly(Fixture f) throws Exception { return automation.demoSnapshot().jobs().stream().filter(j -> j.kind().equals("MONTHLY") && j.user().equals(f.user())).findFirst().orElseThrow(); }
    private static long successes(Fixture f) throws Exception { return number("SELECT COUNT(*) FROM parking_simulation.settlement_operation WHERE session_id=? AND operation_kind='AUTOMATIC' AND status='SUCCESS'", f.id()); }
    private static void subscription() throws Exception {
        policy(APPROVE, APPROVE); Fixture f = fixture(UserType.SUBSCRIBER, true); advance(1);
        check(state(f).equals("EXITED"), "subscriber automatically exits");
        check(service.quote(f.id()).automaticDue().signum() == 0 && successes(f) == 1, "one successful automatic parking debit");
        check(job(f).state().equals("DONE") && job(f).attempts() == 1, "durable job completed once");
        advance(60); check(successes(f) == 1 && number("SELECT COUNT(*) FROM parking_simulation.settlement_exit WHERE session_id=?", f.id()) == 1, "later events cannot duplicate payment or passage");
    }
    private static void fines() throws Exception {
        Fixture f = fixture(UserType.SUBSCRIBER, true);
        try (var c = connect()) { SettlementTestData.fine(c, f.id(), "PARKING_OVERTIME", new BigDecimal("5.00"), "CNY", false); }
        advance(1);
        check(state(f).equals("LEFT_SPOT") && service.quote(f.id()).automaticDue().signum() == 0, "parking collected while fine blocks passage");
        check(service.quote(f.id()).digitalDue().compareTo(new BigDecimal("5.00")) == 0, "fine not included in subscription collection");
        service.payDigital(key(), f.id(), new BigDecimal("5.00"), Method.BANK_CARD, PaymentOutcome.APPROVE); advance(30);
        check(state(f).equals("EXITED") && successes(f) == 1, "fine paid separately without another parking charge");
    }
    private static void subscriptionRetry(AutomaticDemoPolicy.Scenario scenario, Status expected) throws Exception {
        policy(scenario, APPROVE); Fixture f = fixture(UserType.SUBSCRIBER, true); advance(1);
        var first = job(f); long due = now() + 60;
        check(first.state().equals("RETRY") && first.result().equals(expected.name()) && first.dueAt() == due, "failure and deadline persisted");
        check(state(f).equals("LEFT_SPOT") && successes(f) == 0, "failure does not settle or release");
        var restored = new DemoAutomaticSettlement(prepared.repository()::openConnection, "MIA");
        check(restored.demoSnapshot().policy().subscription() == scenario && job(f).attempts() == 1, "recreated service retains scenario and attempt");
        advance(59); check(job(f).attempts() == 1 && successes(f) == 0, "no early attempt on exit polling");
        advance(1); check(job(f).state().equals("DONE") && job(f).attempts() == 2 && state(f).equals("EXITED"), "retry succeeds at deadline and exits");
        check(number("SELECT virtual_at FROM parking_simulation.settlement_operation WHERE operation_id=?", job(f).operation()) == due, "receipt uses actual virtual retry time");
    }
    private static void review() throws Exception {
        policy(DECLINE, APPROVE); Fixture f = fixture(UserType.SUBSCRIBER, true); advance(121);
        check(job(f).state().equals("REVIEW") && job(f).attempts() == 3 && state(f).equals("LEFT_SPOT"), "three failures require review");
        advance(120); check(job(f).attempts() == 3 && successes(f) == 0, "review does not loop new bank attempts");
        policy(APPROVE, APPROVE); automation.retry(run(), job(f).id()); advance(30);
        check(job(f).state().equals("DONE") && job(f).attempts() == 4 && state(f).equals("EXITED"), "operator resumes without reusing an earlier operation id");
        check(number("SELECT COUNT(*) FROM parking_simulation.settlement_operation WHERE session_id=? AND operation_kind='AUTOMATIC' AND status='DECLINED'", f.id()) == 3 && successes(f) == 1, "all failures and one collection retained");
    }
    private static void concurrentSubscription() throws Exception {
        Fixture f = fixture(UserType.SUBSCRIBER, true);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var manual = workers.submit(() -> service.debitSubscription(key(), f.id(), new BigDecimal("16.00"), PaymentOutcome.APPROVE));
            var movement = workers.submit(() -> { advance(1); return true; });
            Result result = manual.get(30, TimeUnit.SECONDS); movement.get(30, TimeUnit.SECONDS);
            check(result.status() == Status.SUCCESS || result.status() == Status.NOTHING_DUE || result.status() == Status.DENY, "manual request has a consistent outcome");
        }
        check(state(f).equals("EXITED") && successes(f) == 1, "one total successful debit under concurrency");
    }
    private static void ineligible() throws Exception {
        Fixture expired = fixture(UserType.SUBSCRIBER, false), identity = fixture(UserType.SUBSCRIBER, true);
        sql("UPDATE parking_simulation.sim_session SET identity_verified=FALSE WHERE session_id=?", identity.id());
        sql("UPDATE parking_simulation.billing_invoice SET identity_verified=FALSE WHERE session_id=?", identity.id());
        Fixture unknown;
        try (var c = connect()) { String u = "A-" + PREFIX + "-" + (++sequence); unknown = new Fixture(MiaIntegrationFixture.sample(c, prepared.airport(), u, u, UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86401, true, sequence), u); }
        advance(1);
        for (Fixture f : List.of(expired, identity, unknown)) check(state(f).equals("LEFT_SPOT") && successes(f) == 0, "ineligible invoice not auto-charged or passed");
        check(number("SELECT COUNT(*) FROM parking_simulation.settlement_auto_job WHERE session_id IN (?,?,?)", expired.id(), identity.id(), unknown.id()) == 0, "no collection job bypasses eligibility");
    }
    private static void rollback() throws Exception {
        Fixture f = fixture(UserType.SUBSCRIBER, true); long clock = now();
        try (var c = connect(); var q = c.createStatement()) {
            q.execute("DROP TRIGGER IF EXISTS parking_simulation.auto_reject_exit");
            q.execute("CREATE TRIGGER parking_simulation.auto_reject_exit BEFORE UPDATE ON parking_simulation.sim_session FOR EACH ROW BEGIN IF OLD.session_id=" + f.id() + " AND NEW.state='EXITED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Injected exit failure'; END IF; END");
        }
        boolean failed = false;
        try { advance(1); } catch (SQLException expected) { failed = true; }
        finally { try (var c = connect(); var q = c.createStatement()) { q.execute("DROP TRIGGER parking_simulation.auto_reject_exit"); } }
        check(failed && state(f).equals("LEFT_SPOT") && successes(f) == 0, "automatic debit rolled back with source EXIT");
        check(number("SELECT COUNT(*) FROM parking_simulation.settlement_auto_job WHERE session_id=?", f.id()) == 0
                && number("SELECT COUNT(*) FROM parking_simulation.settlement_exit WHERE session_id=?", f.id()) == 0, "no partial job or passage");
        check(now() <= clock + 1, "no checkpoint beyond failed event");
        advance(1); check(state(f).equals("EXITED") && successes(f) == 1, "retry safely records one complete exit");
    }
    private static void crash(boolean committed) throws Exception {
        Fixture f = fixture(UserType.SUBSCRIBER, true);
        String launcher = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String java = Path.of(System.getProperty("java.home"), "bin", launcher).toString();
        Process child = new ProcessBuilder(java,
                "-cp", System.getProperty("java.class.path"), AutomaticSettlementIntegrationTest.class.getName(), committed ? "--halt-after" : "--halt-before", Long.toString(f.id())).inheritIO().start();
        if (!child.waitFor(40, TimeUnit.SECONDS)) { child.destroyForcibly(); throw new AssertionError("Crash fixture timed out"); }
        check(child.exitValue() == (committed ? 28 : 27), "child halted without shutdown hooks");
        check(successes(f) == (committed ? 1 : 0), "only committed automatic receipt survives JVM halt");
        advance(1); check(state(f).equals("EXITED") && successes(f) == 1, "airport recovery converges to one charge and passage");
    }
    private static void halt(String mode, long id) throws Exception {
        try (var c = connect()) {
            long run = SettlementTestData.run(c), at = SettlementTestData.now(c); String plate = text("SELECT plate FROM parking_simulation.sim_session WHERE session_id=? AND run_id=?", id, run);
            c.setAutoCommit(false); DemoAutomaticSettlement.atExit(c, "MIA", run, at, id, plate, new org.example.simulation.demo.SimulatedPaymentGateway());
            if (mode.equals("--halt-after")) { c.commit(); Runtime.getRuntime().halt(28); }
            Runtime.getRuntime().halt(27);
        }
    }
    private static Fixture monthFirst, monthSecond;
    /** Test-owned fixtures suppress unrelated traffic, then move only this isolated run forward. */
    private static void quietAt(long at) throws Exception {
        check(at >= now(), "fixture clock only moves forward");
        sql("UPDATE parking_simulation.sim_event SET processed=TRUE WHERE run_id=?", run());
        sql("UPDATE parking_simulation.sim_compliance_event SET processed=TRUE WHERE run_id=?", run());
        sql("UPDATE parking_simulation.sim_reservation SET state='REJECTED',closed_at=? WHERE run_id=? AND state='HELD'", at, run());
        sql("UPDATE parking_simulation.sim_run SET virtual_at=? WHERE run_id=?", at, run());
    }
    private static long boundary() throws Exception { return YearMonth.from(Instant.ofEpochSecond(now()).atZone(ZoneOffset.UTC)).plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond(); }
    private static void monthBoundary() throws Exception {
        quietAt(boundary() - 10); policy(APPROVE, APPROVE);
        String user = "M-" + PREFIX + "-" + (++sequence);
        monthFirst = fixture(UserType.AIRPORT_EMPLOYEE, false, user); monthSecond = fixture(UserType.AIRLINE_STAFF, false, user);
        long due = boundary(); advance(1);
        check(state(monthFirst).equals("EXITED") && state(monthSecond).equals("EXITED"), "staff exits after accrual without immediate parking payment");
        check(!service.quote(monthFirst.id()).monthlyPaid() && monthly(monthFirst).dueAt() == due, "monthly job waits until first day UTC");
        advance(8); check(!service.quote(monthFirst.id()).monthlyPaid() && monthly(monthFirst).attempts() == 0, "no pre-boundary collection");
        advance(1); check(now() == due && service.quote(monthFirst.id()).monthlyPaid() && service.quote(monthSecond.id()).monthlyPaid(), "both invoices collected exactly at boundary");
        var j = monthly(monthFirst); var receipt = new SettlementQueries(prepared.repository()::openConnection, "MIA").receipt(j.operation()).orElseThrow();
        check(j.attempts() == 1 && receipt.items().size() == 2 && receipt.operation().amount().compareTo(new BigDecimal("20.00")) == 0, "same user/month aggregated into one two-item batch");
        check(receipt.operation().at() == due, "monthly receipt timestamp is the virtual calendar boundary");
    }
    private static void supplemental() throws Exception {
        String original = monthly(monthFirst).operation(); Fixture late = fixture(UserType.AIRPORT_EMPLOYEE, false, monthFirst.user()); advance(1);
        var j = monthly(late);
        check(service.quote(late.id()).monthlyPaid() && j.state().equals("DONE") && j.attempts() == 2, "late prior-month entry automatically collected");
        check(!j.operation().equals(original), "supplemental batch has a new immutable receipt");
        var queries = new SettlementQueries(prepared.repository()::openConnection, "MIA");
        check(queries.receipt(original).orElseThrow().items().size() == 2 && queries.receipt(j.operation()).orElseThrow().items().size() == 1, "old batch unchanged and only supplemental invoice recollected");
    }
    private static void monthlyRetry() throws Exception {
        quietAt(boundary() - 10); policy(APPROVE, DECLINE_ONCE); Fixture f = fixture(UserType.AIRLINE_STAFF, false);
        long due = boundary(); advance(10);
        var failed = monthly(f);
        check(failed.state().equals("RETRY") && failed.result().equals("DECLINED") && !service.quote(f.id()).monthlyPaid(), "failed month-end attempt leaves receivable open");
        check(failed.dueAt() == due + 3600, "monthly retry deadline persisted");
        advance(3599); check(monthly(f).attempts() == 1, "monthly retry not early");
        advance(1); var done = monthly(f);
        check(done.state().equals("DONE") && done.attempts() == 2 && service.quote(f.id()).monthlyPaid(), "monthly retry collects once");
        var queries = new SettlementQueries(prepared.repository()::openConnection, "MIA");
        check(queries.receipt(failed.operation()).orElseThrow().operation().status().equals("DECLINED")
                && queries.receipt(done.operation()).orElseThrow().items().size() == 1, "failed batch snapshot is retained beside successful retry");
    }
    private static void catchup() throws Exception {
        quietAt(boundary() - 10); policy(APPROVE, APPROVE); Fixture f = fixture(UserType.AIRPORT_EMPLOYEE, false); advance(1);
        long overdue = monthly(f).dueAt(); quietAt(overdue + 86400 * 5); long actual = now();
        check(monthly(f).attempts() == 0, "startup only schedules, does not charge while paused");
        advance(1); check(service.quote(f.id()).monthlyPaid() && monthly(f).attempts() == 1, "overdue job recovered by next virtual event");
        check(number("SELECT virtual_at FROM parking_simulation.settlement_operation WHERE operation_id=?", monthly(f).operation()) == actual, "catch-up does not invent an earlier payment timestamp");
    }
    private static void concurrentMonth() throws Exception {
        quietAt(boundary() - 10); Fixture f = fixture(UserType.AIRPORT_EMPLOYEE, false); advance(1);
        String month = service.quote(f.id()).billingMonth(); quietAt(boundary());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var manual = workers.submit(() -> service.debitMonth(key(), f.user(), month, "CNY", PaymentOutcome.APPROVE));
            var scheduled = workers.submit(() -> { advance(1); return true; });
            Result result = manual.get(30, TimeUnit.SECONDS); scheduled.get(30, TimeUnit.SECONDS);
            check(result.status() == Status.SUCCESS || result.status() == Status.NOTHING_DUE, "manual and scheduled month collection serialize");
        }
        check(service.quote(f.id()).monthlyPaid() && number("SELECT COUNT(*) FROM parking_simulation.settlement_monthly_attempt_item x JOIN parking_simulation.settlement_operation o ON o.operation_id=x.operation_id WHERE x.session_id=? AND o.status='SUCCESS'", f.id()) == 1, "one successful monthly receipt per invoice");
        check(monthly(f).state().equals("DONE"), "manual collection reconciles pending automatic job");
    }
    private static void inconsistent() throws Exception {
        quietAt(boundary() - 10); Fixture f = fixture(UserType.AIRPORT_EMPLOYEE, false); advance(1);
        sql("UPDATE parking_simulation.settlement_monthly_entry SET amount=amount+1 WHERE session_id=?", f.id());
        advance(9);
        check(monthly(f).state().equals("REVIEW") && monthly(f).result().equals("DENY"), "mismatched ledger denied before bank charge");
        check(!service.quote(f.id()).monthlyPaid(), "bad ledger remains uncollected");
        sql("UPDATE parking_simulation.settlement_monthly_entry SET amount=amount-1 WHERE session_id=?", f.id());
        automation.retry(run(), monthly(f).id()); advance(1);
        check(service.quote(f.id()).monthlyPaid(), "corrected ledger can be retried explicitly");
    }
    private static void scope() throws Exception {
        long before = number("SELECT COUNT(*) FROM parking_simulation.settlement_operation"); var snapshot = automation.demoSnapshot();
        automation.demoSnapshot(); new DemoAutomaticSettlement(prepared.repository()::openConnection, "MIA").demoSnapshot();
        check(number("SELECT COUNT(*) FROM parking_simulation.settlement_operation") == before, "job queries do not execute collections");
        boolean denied = false; try { new DemoAutomaticSettlement(prepared.repository()::openConnection, "FOREIGN").demoSnapshot(); } catch (SQLException expected) { denied = true; }
        check(denied, "foreign airport cannot see policy/jobs");
        policy(ERROR_ONCE, DECLINE_ONCE);
        check(new DemoAutomaticSettlement(prepared.repository()::openConnection, "MIA").demoSnapshot().policy().monthly() == DECLINE_ONCE, "policy persists across service recreation");
        long old = run(); try (var p = prepared.repository().openPlayback(prepared.airport(), true)) { }
        check(run() != old && automation.demoSnapshot().jobs().isEmpty() && automation.demoSnapshot().policy().monthly() == APPROVE, "new run starts with its own frozen policy and no old jobs");
        denied = false; try { automation.scenarios(snapshot.run(), APPROVE, APPROVE); } catch (SQLException expected) { denied = true; }
        check(denied, "stale UI cannot change a newer run");
        try (var c = connect()) {
            c.setAutoCommit(false); denied = false;
            try { DemoAutomaticSettlement.discover(c, old, now()); } catch (SQLException expected) { denied = true; }
            c.rollback(); check(denied, "historical job runner cannot mutate current airport");
        }
    }
    private static String text(String sql, Object... values) throws Exception {
        try (var c = connect(); var q = c.prepareStatement(sql)) { for (int n = 0; n < values.length; n++) q.setObject(n + 1, values[n]); try (var r = q.executeQuery()) { if (!r.next()) throw new AssertionError("Missing fixture row"); return r.getString(1); } }
    }
    private static long number(String sql, Object... values) throws Exception { return Long.parseLong(text(sql, values)); }
    private static void sql(String sql, Object... values) throws Exception {
        try (var c = connect(); var q = c.prepareStatement(sql)) { for (int n = 0; n < values.length; n++) q.setObject(n + 1, values[n]); q.executeUpdate(); }
    }
}
