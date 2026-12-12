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
import static org.example.settlement.SettlementQueries.*;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import org.example.model.User.UserType;
import org.example.integration.SettlementTestData;

/** Persistent query checks on the explicitly owned, isolated test MySQL instance only. */
public final class SettlementRecordsTest {
    private static final String URL = System.getenv("SETTLEMENT_TEST_URL"), DIRECTORY = System.getenv("SETTLEMENT_TEST_DATADIR");
    private static final String PREFIX = UUID.randomUUID().toString().substring(0, 8);
    private static DemoSettlementService service;
    private static SettlementQueries queries;
    private static long run;
    private static int sequence, scenarios, checks;
    private record Fixture(long id, String user, String plate) { }
    private static Connection connect() throws SQLException {
        var c = DriverManager.getConnection(URL, "root", ""); c.setCatalog(SettlementTestData.DATABASE); return c;
    }
    public static void main(String[] args) throws Exception {
        if (URL == null || DIRECTORY == null || !java.nio.file.Path.of(DIRECTORY).endsWith(java.nio.file.Path.of("target", "settlement-it", "data")))
            throw new IllegalStateException("An isolated settlement-it server is required");
        try (var c = DriverManager.getConnection(URL, "root", "")) { SettlementTestData.initialize(c, DIRECTORY); }
        service = new DemoSettlementService(SettlementRecordsTest::connect, SettlementTestData.AIRPORT, new org.example.simulation.demo.SimulatedPaymentGateway());
        queries = new SettlementQueries(SettlementRecordsTest::connect, SettlementTestData.AIRPORT);
        test("persisted receipts, failures, collected totals and passage context", SettlementRecordsTest::history);
        test("literal search, exact invoice IDs, UTC dates and validated filters", SettlementRecordsTest::filters);
        test("stable same-second pagination without duplicate rows", SettlementRecordsTest::pagination);
        test("monthly open balance, failed batch snapshot, retry and paid receipts", SettlementRecordsTest::monthly);
        test("mixed paid/open entries and inconsistent links require reconciliation", SettlementRecordsTest::ledgerStates);
        test("airport, database and receipt scope prevent foreign identity leakage", SettlementRecordsTest::scope);
        test("historical runs remain queryable without mixing current run totals", SettlementRecordsTest::oldRuns);
        test("conservative legacy migration preserves results without inventing metadata", SettlementRecordsTest::migration);
        test("read-only queries and recreated query services preserve persistent records", SettlementRecordsTest::readOnly);
        System.out.println("PASS settlement records: " + scenarios + " scenarios / " + checks + " assertions");
    }
    @FunctionalInterface private interface Check { void run() throws Exception; }
    private static void test(String name, Check check) throws Exception {
        try (var c = connect()) { run = SettlementTestData.newRun(c); }
        check.run(); scenarios++; System.out.println("PASS " + name);
    }
    private static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    private static String key() { return UUID.randomUUID().toString(); }
    private static BigDecimal amount(String value) { return new BigDecimal(value); }
    private static Fixture fixture(UserType type) throws Exception {
        String user = "Q-" + PREFIX + "-" + (++sequence), plate = "Q-" + PREFIX + "-" + sequence;
        return fixture(type, user, plate);
    }
    private static Fixture fixture(UserType type, String user, String plate) throws Exception {
        try (var c = connect()) { return new Fixture(SettlementTestData.session(c, user, plate, type, 7200, true, type == UserType.SUBSCRIBER), user, plate); }
    }
    private static Fixture ordinary() throws Exception { return fixture(UserType.OCCASIONAL); }
    private static Result pay(Fixture f, PaymentOutcome response) throws Exception { return service.payDigital(key(), f.id(), service.quote(f.id()).digitalDue(), Method.MOBILE_PAYMENT, response); }
    private static Result permit(Fixture f) throws Exception { return service.requestExit(key(), f.id(), f.plate(), "EXIT-Q"); }
    private static HistoryFilter hf(String search, String kind, String status, LocalDate from, LocalDate through, int page, int size) {
        return new HistoryFilter(search, kind, status, from, through, run, page, size);
    }
    private static HistoryPage history(String search) throws Exception { return queries.history(hf(search, "", "", null, null, 0, 100)); }
    private static LedgerPage ledger(String search, String month, String state) throws Exception { return queries.ledger(new LedgerFilter(search, month, state, run, 0, 100)); }
    private static BigDecimal collected(HistoryPage p) { return p.collected().stream().map(Amount::value).reduce(ZERO, BigDecimal::add); }
    private static long scalar(String sql) throws Exception {
        try (var c = connect(); var q = c.createStatement(); var r = q.executeQuery(sql)) { r.next(); return r.getLong(1); }
    }
    private static void sql(String sql, Object... args) throws Exception {
        try (var c = connect(); var q = c.prepareStatement(sql)) { for (int i = 0; i < args.length; i++) q.setObject(i + 1, args[i]); q.executeUpdate(); }
    }
    private static void history() throws Exception {
        Fixture f = ordinary(); permit(f); pay(f, PaymentOutcome.DECLINE); pay(f, PaymentOutcome.ERROR);
        Result paid = pay(f, PaymentOutcome.APPROVE); pay(f, PaymentOutcome.APPROVE);
        Result permit = permit(f); Result passed = service.confirmPassage(key(), permit.reference(), f.plate(), "EXIT-Q");
        HistoryPage p = history("#" + f.id());
        check(p.total() == 7 && p.failures() == 3, "all decisions persisted");
        check(collected(p).equals(amount("20.00")), "only successful charge is collected");
        Operation receipt = queries.receipt(paid.operationId()).orElseThrow().operation();
        check(receipt.method().equals("MOBILE_PAYMENT") && receipt.session() == f.id(), "method and session recorded");
        check(receipt.reference().equals(paid.reference()) && receipt.status().equals("SUCCESS"), "original provider receipt");
        Operation pass = queries.receipt(passed.operationId()).orElseThrow().operation();
        check(pass.session() == f.id() && pass.plate().equals(f.plate()) && pass.gate().equals("EXIT-Q"), "passage context resolved despite original null session");
        check(p.rows().getFirst().id().equals(passed.operationId()), "same-second operations ordered by insertion");
    }
    private static void filters() throws Exception {
        Fixture literal = fixture(UserType.OCCASIONAL, "W-" + PREFIX, "LIT_%!" + PREFIX);
        Fixture normal = ordinary(); pay(literal, PaymentOutcome.DECLINE); pay(literal, PaymentOutcome.APPROVE); pay(normal, PaymentOutcome.APPROVE);
        check(history("_%!").total() == 2, "LIKE special characters escaped literally");
        check(history(literal.plate().toLowerCase(Locale.ROOT)).total() == 2, "case-insensitive plate search");
        check(history("#" + normal.id()).total() == 1, "exact invoice search");
        check(queries.history(hf("", "DIGITAL", "DECLINED", null, null, 0, 25)).total() == 1, "action/status combined");
        LocalDate day = LocalDate.of(2026, 12, 31);
        check(queries.history(hf("", "", "", day, day, 0, 25)).total() == 3, "through date inclusive");
        check(queries.history(hf("", "", "", day.plusDays(1), null, 0, 25)).total() == 0, "UTC from date exclusive of earlier day");
        boolean invalid = false; try { hf("", "", "", day.plusDays(1), day, 0, 25); } catch (IllegalArgumentException expected) { invalid = true; }
        check(invalid, "reversed dates rejected");
        invalid = false; try { queries.history(hf("#oops", "", "", null, null, 0, 25)); } catch (IllegalArgumentException expected) { invalid = true; }
        check(invalid, "malformed exact ID rejected");
        invalid = false; try { new LedgerFilter("", "2026-13", "", run, 0, 25); } catch (RuntimeException expected) { invalid = true; }
        check(invalid, "invalid month rejected");
        invalid = false; try { hf("", "", "", null, null, -1, 25); } catch (IllegalArgumentException expected) { invalid = true; }
        check(invalid, "invalid pagination rejected");
    }
    private static void pagination() throws Exception {
        Fixture f = ordinary(); for (int i = 0; i < 31; i++) pay(f, PaymentOutcome.DECLINE);
        HistoryPage first = queries.history(hf("", "", "", null, null, 0, 25));
        HistoryPage second = queries.history(hf("", "", "", null, null, 1, 25));
        check(first.total() == 31 && first.rows().size() == 25 && second.rows().size() == 6, "database pagination and total");
        var ids = new HashSet<String>(); first.rows().forEach(r -> ids.add(r.id())); second.rows().forEach(r -> ids.add(r.id()));
        check(ids.size() == 31, "no duplicates or omissions at same timestamp");
        check(first.rows().equals(queries.history(hf("", "", "", null, null, 0, 25)).rows()), "repeat query stable");
        check(collected(first).signum() == 0 && first.failures() == 31, "summary spans all matching pages and excludes failed amounts");
    }
    private static void monthly() throws Exception {
        Fixture f = fixture(UserType.AIRPORT_EMPLOYEE);
        Fixture second = fixture(UserType.AIRLINE_STAFF, f.user(), "Q2-" + PREFIX + "-" + sequence);
        permit(f); permit(second);
        LedgerPage open = ledger(f.user(), "2026-12", "OPEN");
        check(open.total() == 2 && open.totals().getFirst().open().equals(amount("20.00")), "two open receivables");
        check(open.totals().getFirst().paid().signum() == 0, "accrual is not collection");
        try (var c = connect()) { SettlementTestData.advance(c, DIRECTORY, 60); }
        Result failure = service.debitMonth(key(), f.user(), "2026-12", "CNY", PaymentOutcome.DECLINE);
        Receipt failed = queries.receipt(failure.operationId()).orElseThrow();
        check(failed.items().size() == 2 && failed.operation().month().equals("2026-12"), "failed batch snapshot retained");
        check(failed.items().stream().map(BatchItem::amount).reduce(ZERO, BigDecimal::add).equals(amount("20.00")), "snapshot total matches attempt");
        check(ledger(f.user(), "2026-12", "OPEN").total() == 2, "failure leaves entries open");
        check(collected(history(f.user())).signum() == 0, "declined monthly amount not collected");
        String key = key(); Result success = service.debitMonth(key, f.user(), "2026-12", "CNY", PaymentOutcome.APPROVE);
        service.debitMonth(key, f.user(), "2026-12", "CNY", PaymentOutcome.APPROVE);
        check(queries.receipt(key).orElseThrow().items().size() == 2, "successful batch item snapshot");
        LedgerPage paid = ledger(f.user(), "2026-12", "PAID");
        check(paid.total() == 2 && paid.totals().getFirst().paid().equals(amount("20.00")), "both receivables collected");
        check(paid.rows().stream().allMatch(r -> key.equals(r.operation()) && success.reference().equals(r.reference()) && r.paidAt() != null), "entries link to actual receipt");
        check(ledger(f.user(), "2026-12", "OPEN").total() == 0, "no outstanding amount");
        check(collected(history(f.user())).equals(amount("20.00")), "idempotent batch counted once");
        check(queries.receipt(failure.operationId()).orElseThrow().items().equals(failed.items()), "failed snapshot remains immutable after retry");
        check(queries.history(hf("#" + f.id(), "MONTHLY", "", null, null, 0, 25)).total() == 2, "invoice search includes failed/successful containing batch");
        check(queries.history(hf(second.plate(), "MONTHLY", "SUCCESS", null, null, 0, 25)).rows().getFirst().amount().equals(amount("20.00")), "plate search returns full matching batch without duplication");
        check(ledger("#" + f.id(), "", "").total() == 1, "ledger invoice filter");
        check(queries.ledger(new LedgerFilter(f.user(), "", "", run, 1, 1)).rows().size() == 1, "ledger database pagination");
    }
    private static void ledgerStates() throws Exception {
        Fixture first = fixture(UserType.AIRPORT_EMPLOYEE); permit(first);
        try (var c = connect()) { SettlementTestData.advance(c, DIRECTORY, 60); }
        service.debitMonth(key(), first.user(), "2026-12", "CNY", PaymentOutcome.APPROVE);
        Fixture second = fixture(UserType.AIRLINE_STAFF); permit(second);
        LedgerTotal t = ledger("", "", "").totals().getFirst();
        check(t.accrued().equals(amount("20.00")) && t.paid().equals(amount("10.00")) && t.open().equals(amount("10.00")), "separate accrued, collected, outstanding");
        Fixture unrelated = ordinary(); Result digital = pay(unrelated, PaymentOutcome.APPROVE);
        sql("UPDATE parking_simulation.settlement_monthly_entry SET paid_operation=? WHERE session_id=?", digital.operationId(), second.id());
        LedgerPage review = ledger("", "", "REVIEW");
        check(review.total() == 1 && review.rows().getFirst().session() == second.id(), "invalid paid link flagged");
        check(review.totals().getFirst().paid().signum() == 0 && review.totals().getFirst().review().equals(amount("10.00")), "inconsistent link not counted as paid");
    }
    private static void scope() throws Exception {
        Fixture f = ordinary(); Result payment = pay(f, PaymentOutcome.APPROVE);
        var foreign = new SettlementQueries(SettlementRecordsTest::connect, "FOREIGN");
        check(foreign.history(new HistoryFilter("", "", "", null, null, null, 0, 25)).total() == 0, "airport-scoped history");
        check(foreign.receipt(payment.operationId()).isEmpty() && foreign.runs().isEmpty(), "airport-scoped receipt and runs");
        try (var c = connect(); var q = c.createStatement()) { q.execute("CREATE DATABASE IF NOT EXISTS settlement_query_other"); }
        var otherDb = new SettlementQueries(() -> { var c = connect(); c.setCatalog("settlement_query_other"); return c; }, SettlementTestData.AIRPORT);
        check(otherDb.history(new HistoryFilter("", "", "", null, null, null, 0, 25)).total() == 0, "database-scoped history");
        check(otherDb.receipt(payment.operationId()).isEmpty(), "database-scoped receipt");
        long previous = run;
        try (var c = connect()) { run = SettlementTestData.newRun(c); }
        Result denied = service.payDigital(key(), f.id(), amount("20.00"), Method.BANK_CARD, PaymentOutcome.APPROVE);
        Operation receipt = queries.receipt(denied.operationId()).orElseThrow().operation();
        check(receipt.status().equals("DENY") && receipt.session() == null && receipt.plate() == null && receipt.user() == null, "old-run denial does not leak foreign identity");
        check(history("#" + f.id()).total() == 0, "foreign session not searchable in new run");
        check(queries.history(new HistoryFilter("", "", "", null, null, previous, 0, 25)).total() == 1, "old run remains separately visible");
    }
    private static void oldRuns() throws Exception {
        Fixture staff = fixture(UserType.AIRPORT_EMPLOYEE); permit(staff); long old = run;
        try (var c = connect()) { run = SettlementTestData.newRun(c); }
        Fixture f = ordinary(); pay(f, PaymentOutcome.APPROVE);
        check(history("").total() == 1, "current run filter");
        check(queries.history(new HistoryFilter(staff.user(), "", "", null, null, old, 0, 25)).total() == 1, "historical run history");
        check(ledger(staff.user(), "", "").total() == 0, "current monthly ledger excludes prior run");
        check(queries.ledger(new LedgerFilter(staff.user(), "", "", old, 0, 25)).total() == 1, "prior run ledger available");
        check(queries.runs().getFirst().id() == run && queries.runs().stream().anyMatch(r -> r.id() == old), "run selector includes historical runs");
    }
    private static void migration() throws Exception {
        Fixture f = ordinary(); Result denied = permit(f); Result paid = pay(f, PaymentOutcome.APPROVE);
        Result permit = permit(f); Result passed = service.confirmPassage(key(), permit.reference(), f.plate(), "EXIT-Q");
        Fixture staff = fixture(UserType.AIRPORT_EMPLOYEE); permit(staff);
        try (var c = connect()) { SettlementTestData.advance(c, DIRECTORY, 60); }
        Result month = service.debitMonth(key(), staff.user(), "2026-12", "CNY", PaymentOutcome.APPROVE);
        long count = scalar("SELECT COUNT(*) FROM parking_simulation.settlement_operation");
        sql("DELETE FROM parking_simulation.settlement_operation_context WHERE run_id=?", run);
        sql("DELETE FROM parking_simulation.settlement_monthly_attempt_item WHERE operation_id=?", month.operationId());
        try (var c = connect(); var q = c.createStatement()) {
            q.execute("CREATE DATABASE IF NOT EXISTS settlement_query_other");
            c.setCatalog("settlement_query_other");
            SettlementSchema.initialize(c);
        }
        check(queries.receipt(paid.operationId()).isEmpty() && queries.receipt(month.operationId()).isEmpty(),
                "initializing a different layout cannot backfill this airport");
        try (var c = connect()) { SettlementSchema.initialize(c); SettlementSchema.initialize(c); }
        check(queries.receipt(paid.operationId()).orElseThrow().operation().method() == null, "old payment method stays unknown");
        check(queries.receipt(passed.operationId()).orElseThrow().operation().session() == f.id(), "legacy passage scope recovered");
        check(queries.receipt(month.operationId()).orElseThrow().items().size() == 1, "paid monthly scope/items recovered");
        check(ledger(staff.user(), "2026-12", "PAID").total() == 1, "legacy monthly entry still paid");
        check(queries.receipt(denied.operationId()).isEmpty(), "ambiguous legacy denial is not assigned invented scope");
        check(scalar("SELECT COUNT(*) FROM parking_simulation.settlement_operation") == count, "legacy results preserved, migration idempotent");
    }
    private static void readOnly() throws Exception {
        Fixture f = ordinary(); Result result = pay(f, PaymentOutcome.APPROVE);
        long operations = scalar("SELECT COUNT(*) FROM parking_simulation.settlement_operation");
        long contexts = scalar("SELECT COUNT(*) FROM parking_simulation.settlement_operation_context");
        long source = scalar("SELECT SUM(CRC32(CONCAT(session_id,run_id,plate,state))) FROM parking_simulation.sim_session");
        var recreated = new SettlementQueries(SettlementRecordsTest::connect, SettlementTestData.AIRPORT);
        recreated.runs(); recreated.history(hf("", "", "", null, null, 0, 25));
        recreated.ledger(new LedgerFilter("", "", "", run, 0, 25));
        check(recreated.receipt(result.operationId()).orElseThrow().operation().reference().equals(result.reference()), "new instance reads persistent result");
        check(scalar("SELECT COUNT(*) FROM parking_simulation.settlement_operation") == operations && scalar("SELECT COUNT(*) FROM parking_simulation.settlement_operation_context") == contexts, "queries write no operations/context");
        check(scalar("SELECT SUM(CRC32(CONCAT(session_id,run_id,plate,state))) FROM parking_simulation.sim_session") == source, "source data unchanged by queries");
    }
}
