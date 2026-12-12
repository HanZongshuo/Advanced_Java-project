/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import org.example.simulation.demo.PaymentOutcome;

import org.example.simulation.demo.DemoSettlementService;

import static org.example.settlement.Settlement.*;

import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.model.User.UserType;
import org.example.integration.SettlementTestData;

/** Real MySQL checks restricted to a separately owned target/settlement-it/data server. */
public final class SettlementIntegrationTest {
    private static final String URL = System.getenv("SETTLEMENT_TEST_URL");
    private static final String DIRECTORY = System.getenv("SETTLEMENT_TEST_DATADIR");
    private static DemoSettlementService service;
    private static int passed, checks, sequence;
    private static final String PREFIX = UUID.randomUUID().toString().substring(0, 8);

    public static void main(String[] args) throws Exception {
        if (URL == null || DIRECTORY == null || !java.nio.file.Path.of(DIRECTORY).endsWith(java.nio.file.Path.of("target", "settlement-it", "data")))
            throw new IllegalStateException("An isolated settlement-it URL and data directory are required");
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (var c = DriverManager.getConnection(URL, "root", "")) { SettlementTestData.initialize(c, DIRECTORY); SettlementTestData.newRun(c); }
        service = new DemoSettlementService(SettlementIntegrationTest::connect, SettlementTestData.AIRPORT, new org.example.simulation.demo.SimulatedPaymentGateway());
        run("ordinary fee plus fine, decline/error, stale amount, successful payment and one gate passage", SettlementIntegrationTest::ordinary);
        run("subscription debit and immediate digital fine are separate", SettlementIntegrationTest::subscriber);
        run("staff monthly accrual, month boundary, failed debit, retry and duplicate batch", SettlementIntegrationTest::monthly);
        run("covered transport parking does not waive fines", SettlementIntegrationTest::transport);
        run("unknown amounts and unverified identity block both payment and exit", SettlementIntegrationTest::review);
        run("expired subscription falls back to full digital payment", SettlementIntegrationTest::expiredSubscription);
        run("corrected wrong-parking fine is waived without changing the violation row", SettlementIntegrationTest::corrected);
        run("new fine after authorization blocks actual passage until cleared", SettlementIntegrationTest::lateFine);
        run("expired permit and mismatched gate remain closed", SettlementIntegrationTest::expiredPermit);
        run("legacy-exited and missing-invoice sessions cannot be released again", SettlementIntegrationTest::legacyAndMissing);
        run("different currencies are not silently added", SettlementIntegrationTest::currency);
        run("concurrent different payment IDs charge once", SettlementIntegrationTest::concurrentDifferentIds);
        run("concurrent identical requests return one original receipt", SettlementIntegrationTest::concurrentSameId);
        run("reused operation ID with changed request is rejected", SettlementIntegrationTest::keyMismatch);
        run("database failure after simulated approval rolls back and remains retryable", SettlementIntegrationTest::rollback);
        run("schema DDL cannot implicitly commit an active transaction", SettlementIntegrationTest::ddlGuard);
        run("airport and layout scope prevent foreign settlement", SettlementIntegrationTest::scope);
        run("provider result changes do not change request identity or recharge a replay", SettlementIntegrationTest::outcomeReplay);
        run("pre-refactor payment fingerprints replay without a second provider charge", SettlementIntegrationTest::legacyFingerprint);
        System.out.println("PASS settlement integration: " + passed + " scenarios / " + checks + " assertions");
    }

    private static Connection connect() throws SQLException {
        var c = DriverManager.getConnection(URL, "root", ""); c.setCatalog(SettlementTestData.DATABASE); return c;
    }
    private static Fixture fixture(UserType category, long seconds, boolean verified, boolean subscribed) throws Exception {
        try (var c = connect()) {
            String user = "IT-" + PREFIX + "-" + (++sequence), plate = "IT-" + PREFIX + "-" + sequence;
            return new Fixture(SettlementTestData.session(c, user, plate, category, seconds, verified, subscribed), user, plate);
        }
    }
    private static Fixture ordinaryFixture() throws Exception { return fixture(UserType.OCCASIONAL, 7200, true, false); }
    private static String key() { return UUID.randomUUID().toString(); }
    private static BigDecimal amount(String value) { return new BigDecimal(value); }
    private static Result pay(Fixture f, PaymentOutcome response) throws Exception {
        return service.payDigital(key(), f.id(), service.quote(f.id()).digitalDue(), Method.BANK_CARD, response);
    }
    private static Result permit(Fixture f) throws Exception { return service.requestExit(key(), f.id(), f.plate(), "EXIT-1"); }
    private static void fine(Fixture f, String type, String value, String currency, boolean resolved) throws Exception {
        try (var c = connect()) { SettlementTestData.fine(c, f.id(), type, amount(value), currency, resolved); }
    }

    private static void ordinary() throws Exception {
        Fixture f = ordinaryFixture(); fine(f, "PARKING_OVERTIME", "50.00", "CNY", false);
        String original = source(f);
        check(service.quote(f.id()).digitalDue().equals(amount("70.00")), "parking plus fine");
        check(permit(f).status() == Status.DENY, "unpaid gate denied");
        check(pay(f, PaymentOutcome.DECLINE).status() == Status.DECLINED, "decline recorded");
        check(pay(f, PaymentOutcome.ERROR).status() == Status.ERROR, "provider error recorded");
        check(service.quote(f.id()).digitalDue().equals(amount("70.00")), "failures do not pay balance");
        check(service.payDigital(key(), f.id(), amount("20.00"), Method.MOBILE_PAYMENT, PaymentOutcome.APPROVE).status() == Status.DENY, "stale quote not charged");
        check(pay(f, PaymentOutcome.APPROVE).status() == Status.SUCCESS, "payment approved");
        Result p = permit(f); check(p.status() == Status.ALLOW, "paid gate allowed");
        check(service.confirmPassage(key(), p.reference(), "WRONG-PLATE", "EXIT-1").status() == Status.DENY, "plate mismatch");
        check(service.confirmPassage(key(), p.reference(), f.plate(), "EXIT-2").status() == Status.DENY, "gate mismatch");
        String passKey = key(); Result pass = service.confirmPassage(passKey, p.reference(), f.plate(), "EXIT-1");
        check(pass.status() == Status.PASSED, "sensor confirms passage");
        check(service.confirmPassage(passKey, p.reference(), f.plate(), "EXIT-1").equals(pass), "same passage request idempotent");
        check(service.confirmPassage(key(), p.reference(), f.plate(), "EXIT-1").status() == Status.DENY, "different request cannot pass twice");
        check(permit(f).status() == Status.DENY, "already passed cannot reopen");
        var replayedBarrier = new SimulatedExitGate(service);
        check(replayedBarrier.request(p.operationId(), f.id(), f.plate(), "EXIT-1").status() == Status.DENY && replayedBarrier.permitId() == null,
                "historical authorization cannot reopen a passed gate");
        check(source(f).equals(original), "original session, invoice and violations unchanged");
    }

    private static void subscriber() throws Exception {
        Fixture f = fixture(UserType.SUBSCRIBER, 7200, true, true); fine(f, "PARKING_OVERTIME", "50.00", "CNY", false);
        check(service.quote(f.id()).automaticDue().equals(amount("16.00")), "discounted parking for debit");
        check(service.quote(f.id()).digitalDue().equals(amount("50.00")), "fine remains digital");
        check(service.debitSubscription(key(), f.id(), amount("16.00"), PaymentOutcome.DECLINE).status() == Status.DECLINED, "failed debit");
        check(permit(f).status() == Status.DENY, "failed debit blocks gate");
        check(service.debitSubscription(key(), f.id(), amount("16.00"), PaymentOutcome.APPROVE).status() == Status.SUCCESS, "successful debit");
        check(permit(f).status() == Status.DENY, "unpaid fine still blocks gate");
        pay(f, PaymentOutcome.APPROVE); check(permit(f).status() == Status.ALLOW, "both components cleared");
    }

    private static void monthly() throws Exception {
        Fixture first = fixture(UserType.AIRPORT_EMPLOYEE, 7200, true, false);
        Fixture second;
        try (var c = connect()) { second = new Fixture(SettlementTestData.session(c, first.user(), "IT-SECOND-" + PREFIX, UserType.AIRLINE_STAFF, 7200, true, false), first.user(), "IT-SECOND-" + PREFIX); }
        fine(first, "PARKING_OVERTIME", "50.00", "CNY", false);
        check(permit(first).status() == Status.DENY, "staff fine due immediately");
        check(service.quote(first.id()).monthlyPosted() && !service.quote(first.id()).monthlyPaid(), "receivable is not a paid charge");
        pay(first, PaymentOutcome.APPROVE);
        check(permit(first).status() == Status.ALLOW && permit(second).status() == Status.ALLOW, "staff parking can leave against accrued account");
        check(permit(first).status() == Status.ALLOW && count("settlement_monthly_entry", "user_id='" + first.user() + "'") == 2, "no duplicate monthly entries");
        String month = service.quote(first.id()).billingMonth();
        check(service.debitMonth(key(), first.user(), month, "CNY", PaymentOutcome.APPROVE).status() == Status.DENY, "month must be closed");
        try (var c = connect()) { SettlementTestData.advance(c, DIRECTORY, 60); }
        check(service.debitMonth(key(), first.user(), month, "CNY", PaymentOutcome.DECLINE).status() == Status.DECLINED, "monthly failure");
        check(!service.quote(first.id()).monthlyPaid(), "failed batch leaves receivable unpaid");
        String batchKey = key(); Result result = service.debitMonth(batchKey, first.user(), month, "CNY", PaymentOutcome.APPROVE);
        check(result.status() == Status.SUCCESS && result.amount().equals(amount("20.00")), "two staff invoices collected together");
        check(service.quote(first.id()).monthlyPaid() && service.quote(second.id()).monthlyPaid(), "both entries paid atomically");
        check(service.debitMonth(batchKey, first.user(), month, "CNY", PaymentOutcome.APPROVE).equals(result), "batch retry returns original receipt");
        check(service.debitMonth(key(), first.user(), month, "CNY", PaymentOutcome.APPROVE).status() == Status.NOTHING_DUE, "no second monthly charge");
    }

    private static void transport() throws Exception {
        Fixture f = fixture(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 7200, true, true);
        check(permit(f).status() == Status.ALLOW, "valid transport plan covers parking");
        fine(f, "PARKING_OVERTIME", "50.00", "CNY", false);
        check(permit(f).status() == Status.DENY, "coverage does not cover fine");
        pay(f, PaymentOutcome.APPROVE); check(permit(f).status() == Status.ALLOW, "fine paid");
    }
    private static void review() throws Exception {
        for (Fixture f : List.of(fixture(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86401, true, true), fixture(UserType.OCCASIONAL, 7200, false, false))) {
            check(service.quote(f.id()).blocked() != null, "review reason exists");
            check(permit(f).status() == Status.DENY, "review blocks gate");
            check(service.payDigital(key(), f.id(), amount("1.00"), Method.BANK_CARD, PaymentOutcome.APPROVE).status() == Status.DENY, "review blocks charge");
        }
    }
    private static void expiredSubscription() throws Exception {
        Fixture f = fixture(UserType.SUBSCRIBER, 7200, true, false);
        check(service.quote(f.id()).digitalDue().equals(amount("20.00")), "expired plan full price");
        check(service.debitSubscription(key(), f.id(), amount("20.00"), PaymentOutcome.APPROVE).status() == Status.DENY, "no automatic debit for expired plan");
        pay(f, PaymentOutcome.APPROVE); check(permit(f).status() == Status.ALLOW, "digital fallback works");
    }
    private static void corrected() throws Exception {
        Fixture f = ordinaryFixture(); fine(f, "UNAUTHORIZED_PARKING", "100.00", "CNY", true);
        String original = source(f);
        check(service.quote(f.id()).fines().equals(ZERO) && service.quote(f.id()).items().getFirst().waived(), "corrected wrong parking is not charged as escape");
        check(pay(f, PaymentOutcome.APPROVE).amount().equals(amount("20.00")), "only parking charged");
        check(source(f).equals(original), "original fine row not rewritten");
    }
    private static void lateFine() throws Exception {
        Fixture f = ordinaryFixture(); pay(f, PaymentOutcome.APPROVE); Result p = permit(f);
        fine(f, "EXIT_TIMEOUT", "30.00", "CNY", false);
        check(service.confirmPassage(key(), p.reference(), f.plate(), "EXIT-1").status() == Status.DENY, "late fine checked at sensor");
        check(pay(f, PaymentOutcome.APPROVE).amount().equals(amount("30.00")), "collect only added fine");
        Result fresh = permit(f); check(service.confirmPassage(key(), fresh.reference(), f.plate(), "EXIT-1").status() == Status.PASSED, "new permit and cleared balance");
    }
    private static void expiredPermit() throws Exception {
        Fixture f = ordinaryFixture(); pay(f, PaymentOutcome.APPROVE);
        var barrier = new SimulatedExitGate(service);
        check(barrier.request(key(), f.id(), f.plate(), "EXIT-1").status() == Status.ALLOW, "barrier permit");
        try (var c = connect()) { SettlementTestData.advance(c, DIRECTORY, 60); }
        check(barrier.pass(key()).status() == Status.DENY && barrier.permitId() == null, "exact expiry closes gate");
        check(barrier.request(key(), f.id(), "OTHER", "EXIT-1").status() == Status.DENY && barrier.permitId() == null, "wrong plate cannot open barrier");
    }
    private static void legacyAndMissing() throws Exception {
        Fixture f = ordinaryFixture();
        try (var c = connect(); var q = c.prepareStatement("UPDATE parking_simulation.sim_session SET state='EXITED',exited_at=? WHERE session_id=?")) {
            q.setLong(1, SettlementTestData.now(c)); q.setLong(2, f.id()); q.executeUpdate();
        }
        check(permit(f).status() == Status.DENY && pay(f, PaymentOutcome.APPROVE).status() == Status.DENY, "legacy exit cannot be charged or reopened");
        check(service.requestExit(key(), Long.MAX_VALUE, "UNKNOWN", "EXIT-1").status() == Status.DENY, "missing session denied");
        Fixture noInvoice = ordinaryFixture();
        try (var c = connect(); var q = c.prepareStatement("DELETE FROM parking_simulation.billing_invoice WHERE session_id=?")) { q.setLong(1, noInvoice.id()); q.executeUpdate(); }
        check(permit(noInvoice).status() == Status.DENY, "missing invoice denied");
    }
    private static void currency() throws Exception {
        Fixture f = ordinaryFixture(); fine(f, "EXIT_TIMEOUT", "30.00", "EUR", false);
        check(service.quote(f.id()).blocked() != null && permit(f).status() == Status.DENY, "currency mismatch reviewed");
    }
    private static void concurrentDifferentIds() throws Exception {
        Fixture f = ordinaryFixture(); List<Result> results = parallel(10, () -> service.payDigital(key(), f.id(), amount("20.00"), Method.BANK_CARD, PaymentOutcome.APPROVE));
        check(results.stream().filter(r -> r.status() == Status.SUCCESS).count() == 1, "one successful charge across different IDs");
        check(service.quote(f.id()).digitalPaid().equals(amount("20.00")), "no overcharge");
    }
    private static void concurrentSameId() throws Exception {
        Fixture f = ordinaryFixture(); String id = key();
        List<Result> results = parallel(8, () -> service.payDigital(id, f.id(), amount("20.00"), Method.SUBSCRIPTION_CARD, PaymentOutcome.APPROVE));
        check(results.stream().allMatch(r -> r.equals(results.getFirst()) && r.status() == Status.SUCCESS), "same receipt for all retries");
        check(count("settlement_operation", "operation_id='" + id + "'") == 1, "one stored operation");
    }
    private static void keyMismatch() throws Exception {
        Fixture f = ordinaryFixture(); String id = key(); service.payDigital(id, f.id(), amount("20.00"), Method.BANK_CARD, PaymentOutcome.APPROVE);
        boolean rejected = false;
        try { service.payDigital(id, f.id(), amount("20.00"), Method.MOBILE_PAYMENT, PaymentOutcome.APPROVE); } catch (SQLException expected) { rejected = true; }
        check(rejected, "changed idempotent payload rejected");
        check(service.quote(f.id()).digitalPaid().equals(amount("20.00")), "original receipt retained");
    }
    private static void rollback() throws Exception {
        Fixture f = ordinaryFixture(); String id = "ROLLBACK-" + PREFIX;
        try (var c = connect(); var q = c.createStatement()) {
            q.execute("DROP TRIGGER IF EXISTS parking_simulation.settlement_it_reject");
            q.execute("CREATE TRIGGER parking_simulation.settlement_it_reject BEFORE UPDATE ON parking_simulation.settlement_operation FOR EACH ROW BEGIN IF NEW.operation_id='" + id + "' AND NEW.status='SUCCESS' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Intentional test failure'; END IF; END");
        }
        AtomicInteger calls = new AtomicInteger(); PaymentGateway delegate = new org.example.simulation.demo.SimulatedPaymentGateway();
        DemoSettlementService failing = new DemoSettlementService(SettlementIntegrationTest::connect, SettlementTestData.AIRPORT, request -> { calls.incrementAndGet(); return delegate.charge(request); });
        boolean failed = false;
        try { failing.payDigital(id, f.id(), amount("20.00"), Method.BANK_CARD, PaymentOutcome.APPROVE); } catch (SQLException expected) { failed = true; }
        check(failed && calls.get() == 1, "database failed after simulated approval");
        check(count("settlement_operation", "operation_id='" + id + "'") == 0 && service.quote(f.id()).digitalDue().equals(amount("20.00")), "no partial ledger or paid balance");
        try (var c = connect(); var q = c.createStatement()) { q.execute("DROP TRIGGER parking_simulation.settlement_it_reject"); }
        check(service.payDigital(id, f.id(), amount("20.00"), Method.BANK_CARD, PaymentOutcome.APPROVE).status() == Status.SUCCESS, "same ID retries after rollback");
    }
    private static void outcomeReplay() throws Exception {
        Fixture f=ordinaryFixture();String id=key();
        Result declined=service.payDigital(id,f.id(),amount("20.00"),Method.BANK_CARD,PaymentOutcome.DECLINE);
        AtomicInteger calls=new AtomicInteger();
        var core=new org.example.settlement.SettlementService(SettlementIntegrationTest::connect,SettlementTestData.AIRPORT,request -> {
            calls.incrementAndGet();return new PaymentGateway.Response(Status.SUCCESS,"CUSTOM-"+request.idempotencyKey(),"Approved externally");
        });
        check(core.payDigital(id,f.id(),amount("20.00"),Method.BANK_CARD).equals(declined) && calls.get()==0,
                "same request returns original decline even when the provider would now approve");
        check(core.payDigital(key(),f.id(),amount("20.00"),Method.BANK_CARD).status()==Status.SUCCESS && calls.get()==1,
                "a new attempt ID can retry with an actual provider response and no demo parameter");
    }
    private static void legacyFingerprint() throws Exception {
        Fixture f=ordinaryFixture();String id=key();
        Result original=service.payDigital(id,f.id(),amount("20.00"),Method.BANK_CARD,PaymentOutcome.APPROVE);
        try(var c=connect();var q=c.prepareStatement("UPDATE parking_simulation.settlement_operation SET payload_hash=? WHERE operation_id=?")) {
            String canonical=c.getCatalog()+"|"+SettlementTestData.AIRPORT+"|DIGITAL|"+f.id()+"|20.00|BANK_CARD|APPROVE";
            q.setString(1,java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            q.setString(2,id);q.executeUpdate();
        }
        AtomicInteger calls=new AtomicInteger();
        var core=new org.example.settlement.SettlementService(SettlementIntegrationTest::connect,SettlementTestData.AIRPORT,request -> {
            calls.incrementAndGet();throw new AssertionError("Legacy replay must not reach the payment provider");
        });
        check(core.payDigital(id,f.id(),amount("20.00"),Method.BANK_CARD).equals(original) && calls.get()==0,
                "legacy receipt remains replayable after outcome parameters are removed");
        boolean rejected=false;
        try { core.payDigital(id,f.id(),amount("20.00"),Method.MOBILE_PAYMENT); } catch(SQLException expected) { rejected=true; }
        check(rejected,"legacy compatibility does not allow changed payment request data");
    }
    private static void ddlGuard() throws Exception {
        try (var c = connect()) {
            c.setAutoCommit(false); boolean refused = false;
            try { SettlementSchema.initialize(c); } catch (SQLException expected) { refused = true; }
            check(refused && !c.getAutoCommit(), "schema init refused inside transaction"); c.rollback();
        }
    }
    private static void scope() throws Exception {
        Fixture f = ordinaryFixture(); var wrong = new DemoSettlementService(SettlementIntegrationTest::connect, "OTHER", new org.example.simulation.demo.SimulatedPaymentGateway());
        check(wrong.list().isEmpty(), "foreign airport has no invoice list");
        boolean rejected = false;
        try { wrong.quote(f.id()); } catch (SQLException expected) { rejected = true; }
        check(rejected, "foreign airport cannot read account");
        var wrongDatabase = new DemoSettlementService(() -> { var c = connect(); c.setCatalog("parking_simulation"); return c; }, SettlementTestData.AIRPORT, new org.example.simulation.demo.SimulatedPaymentGateway());
        rejected = false; try { wrongDatabase.quote(f.id()); } catch (SQLException expected) { rejected = true; }
        check(rejected, "foreign layout database blocked");
    }

    private static List<Result> parallel(int count, Callable<Result> action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try { var tasks = new ArrayList<Callable<Result>>(); for (int i=0;i<count;i++) tasks.add(action); var results = new ArrayList<Result>(); for (var future : pool.invokeAll(tasks)) results.add(future.get(15, TimeUnit.SECONDS)); return results; }
        finally { pool.shutdownNow(); }
    }
    private static long count(String table, String condition) throws SQLException {
        try (var c = connect(); var q = c.createStatement(); var rows = q.executeQuery("SELECT COUNT(*) FROM parking_simulation." + table + " WHERE " + condition)) { rows.next(); return rows.getLong(1); }
    }
    private static String source(Fixture f) throws SQLException {
        var result = new StringBuilder();
        try (var c = connect()) {
            for (String sql : List.of("SELECT * FROM parking_simulation.sim_session WHERE session_id=" + f.id(),
                    "SELECT * FROM parking_simulation.billing_invoice WHERE session_id=" + f.id(),
                    "SELECT * FROM parking_simulation.sim_violation WHERE (run_id,arrival_number)=(SELECT run_id,arrival_number FROM parking_simulation.sim_session WHERE session_id=" + f.id() + ") ORDER BY violation_id")) {
                try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { while (rows.next()) for (int i=1;i<=rows.getMetaData().getColumnCount();i++) result.append(rows.getString(i)).append('|'); }
            }
        }
        return result.toString();
    }
    private static void check(boolean condition, String label) { checks++; if (!condition) throw new AssertionError(label); }
    private static void run(String label, Checked test) throws Exception { test.run(); passed++; System.out.println("PASS " + label); }
    @FunctionalInterface private interface Checked { void run() throws Exception; }
    private record Fixture(long id, String user, String plate) { }
}
