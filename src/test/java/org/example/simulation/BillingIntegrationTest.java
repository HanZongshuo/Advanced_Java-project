/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.example.billing.*;
import org.example.config.*;
import org.example.model.*;
import org.example.persistence.MysqlAirportRepository;

/** Real MySQL tests, restricted to an explicitly named isolated server under target/mysql-billing-it/data. */
public final class BillingIntegrationTest {
    private static final long PARKED_AT = 1_800_000_000L;
    private static final String DATABASE = "billing_module_test";
    private static final String URL = System.getenv("MIA_BILLING_TEST_URL");
    private static final BillingRepository INVOICES = new BillingRepository();
    private static final String USER = System.getenv().getOrDefault("MIA_BILLING_TEST_USER", "root");
    private static final String PASSWORD = System.getenv().getOrDefault("MIA_BILLING_TEST_PASSWORD", "");
    private static TariffPolicy policy;
    private static AirportConfiguration airport;
    private static int spotIndex;
    private static int passed;

    public static void main(String[] args) throws Exception {
        if (URL == null) throw new IllegalStateException("Set MIA_BILLING_TEST_URL for an isolated test server");
        Class.forName("com.mysql.cj.jdbc.Driver");
        // This suite exercises invoice issuance independently of the airport operations modules.
        System.setProperty("parking.localSettlement", "false");
        System.setProperty("parking.localMaintenance", "false");
        System.setProperty("parking.localSecurityOperations", "false");
        System.setProperty("parking.localAccessibility", "false");
        policy = TariffPolicy.loadDefault();
        if (args.length == 2 && args[0].startsWith("--crash-")) { crashWriter(args[0], Long.parseLong(args[1])); return; }
        initialize();
        run("normal PARK -> LEAVE_SPOT -> EXIT bills parking only and schedules dynamic travel", BillingIntegrationTest::normalLifecycle);
        run("duplicate/concurrent issuance returns one original invoice", BillingIntegrationTest::concurrentIssuance);
        run("invoice policy snapshot survives tariff changes and new connections", BillingIntegrationTest::policySnapshot);
        run("failed invoice insert rolls back spot, session and event acknowledgement", BillingIntegrationTest::rollback);
        run("schema initialization cannot commit an active event transaction", BillingIntegrationTest::ddlBoundary);
        run("professional over-limit invoice is explicitly pending policy review", BillingIntegrationTest::professionalReview);
        run("JVM halt before commit leaves event recoverable without a partial invoice", () -> crashRecovery(false));
        run("JVM halt after commit preserves exactly one complete invoice", () -> crashRecovery(true));
        run("existing simulator runs and resumes with invoices on every vacated session", BillingIntegrationTest::simulatorRegression);
        run("invoice page isolates airports and databases, filters, pages, snapshots and separates currencies", BillingIntegrationTest::invoicePage);
        System.out.println("PASS MySQL billing integration: " + passed + " scenarios; server data retained under target/mysql-billing-it");
    }

    private static void initialize() throws Exception {
        String expectedDir = System.getenv("MIA_BILLING_TEST_DATADIR");
        if (expectedDir == null) throw new IllegalStateException("Set MIA_BILLING_TEST_DATADIR to the isolated server's data directory");
        Path expected = Paths.get(expectedDir).toRealPath();
        if (!expected.endsWith(Paths.get("target", "mysql-billing-it", "data")))
            throw new IllegalStateException("Integration tests require an isolated target/mysql-billing-it/data directory");
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            try (Statement query = connection.createStatement(); ResultSet rows = query.executeQuery("SELECT @@datadir")) {
                rows.next();
                if (!Paths.get(rows.getString(1)).toRealPath().equals(expected)) throw new IllegalStateException("Test URL points to a different server data directory");
            }
            boolean simulationSchema;
            try (Statement query = connection.createStatement(); ResultSet rows = query.executeQuery("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='parking_simulation'")) {
                rows.next(); simulationSchema = rows.getInt(1) != 0;
            }
            if (simulationSchema) {
                try (Statement query = connection.createStatement(); ResultSet rows = query.executeQuery("SELECT marker FROM parking_simulation.billing_test_owner")) {
                    if (!rows.next() || !rows.getString(1).equals("billing-invoices-integration-only")) throw new IllegalStateException("Existing schema is not owned by this test suite");
                }
            }
            try (Statement statement = connection.createStatement()) { statement.execute("CREATE DATABASE IF NOT EXISTS " + DATABASE + " CHARACTER SET utf8mb4 COLLATE utf8mb4_bin"); }
            connection.setCatalog(DATABASE);
            script(connection, "/simulation-schema.sql");
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS parking_simulation.billing_test_owner (marker VARCHAR(80) PRIMARY KEY)");
                statement.execute("INSERT IGNORE INTO parking_simulation.billing_test_owner VALUES ('billing-invoices-integration-only')");
            }
            BillingSchema.initialize(connection);
        }
        MysqlAirportRepository repository = new MysqlAirportRepository(databaseUrl(DATABASE), USER, PASSWORD);
        repository.initializeIfEmpty(BillingIntegrationTest::seedLayout);
        airport = repository.load();
    }

    private static AirportConfiguration seedLayout() throws IOException {
        try (var input = BillingIntegrationTest.class.getResourceAsStream("/mia-airport.xml")) {
            return new AirportLayoutGenerator().generate(new AirportXmlLoader().load(input));
        }
    }

    private static Connection connect() throws SQLException {
        Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
        connection.setCatalog(DATABASE); return connection;
    }

    private static String databaseUrl(String database) {
        int query = URL.indexOf('?');
        String server = query < 0 ? URL : URL.substring(0, query);
        int slash = server.indexOf('/', "jdbc:mysql://".length());
        return server.substring(0, slash + 1) + database + (query < 0 ? "" : URL.substring(query));
    }

    private static void normalLifecycle() throws Exception {
        Fixture fixture = fixture("PENDING", "NORMAL", "OCCASIONAL", 7200);
        try (Connection connection = connect()) {
            process(connection, nextEvent(connection, fixture.runId()));
            check(INVOICES.find(connection, fixture.sessionId()).isEmpty(), "No invoice before vacating");
            process(connection, nextEvent(connection, fixture.runId()));
            Invoice invoice = INVOICES.find(connection, fixture.sessionId()).orElseThrow();
            check(invoice.context().billableSeconds() == 7200 && invoice.quote().parkingAmount().toPlainString().equals("20.00"), "actual parking seconds and amount");
            check(spotStatus(connection, fixture.spotId()).equals("AVAILABLE"), "spot released before exit");
            var exit = nextEvent(connection, fixture.runId());
            long travel = exit.at() - (PARKED_AT + 7200);
            // The isolated lifecycle has no airport layout for travel distance and all bays are free.
            double expectedTravel = TravelTimeCalculator.expectedSeconds(300, 0);
            check(exit.type() == SimulationRunner.EventType.EXIT
                    && travel >= Math.ceil(expectedTravel * 0.9) && travel <= Math.ceil(expectedTravel * 1.1),
                    "normal exit travel uses the fallback distance, free bays and seeded variation");
            process(connection, exit);
            check(sessionState(connection, fixture.sessionId()).equals("EXITED"), "scheduled exit completes");
            check(countInvoices(connection, fixture.sessionId()) == 1, "exactly one invoice");
        }
    }

    private static void concurrentIssuance() throws Exception {
        Fixture fixture = fixture("LEFT_SPOT", "CONCURRENT", "SUBSCRIBER", 7200);
        ExecutorService executor = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Invoice>> work = new ArrayList<>();
            for (int i = 0; i < 12; i++) work.add(() -> {
                try (Connection connection = connect()) {
                    connection.setAutoCommit(false);
                    Invoice invoice = new BillingService(policy).issue(connection, fixture.sessionId(), PARKED_AT + 7200);
                    connection.commit(); return invoice;
                }
            });
            for (Future<Invoice> result : executor.invokeAll(work))
                check(result.get().quote().parkingAmount().toPlainString().equals("16.00"), "all concurrent readers see the same invoice");
        } finally { executor.shutdownNow(); }
        try (Connection connection = connect()) { check(countInvoices(connection, fixture.sessionId()) == 1, "unique session invoice"); }
    }

    private static void policySnapshot() throws Exception {
        Fixture fixture = fixture("LEFT_SPOT", "POLICY", "OCCASIONAL", 7200);
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            Invoice first = new BillingService(policy).issue(connection, fixture.sessionId(), PARKED_AT + 7200);
            connection.commit();
            TariffPolicy revised = new TariffPolicy("DEMO-CHANGED", policy.currency(), "Changed test rates", true,
                    List.of(new TariffPolicy.Band(Long.MAX_VALUE, new java.math.BigDecimal("99.00"))),
                    policy.dailyBands(), policy.weeklyPrice(), true, true);
            Invoice repeated = new BillingService(revised).issue(connection, fixture.sessionId(), PARKED_AT + 8000);
            check(repeated.equals(first), "configuration changes do not rewrite issued invoice");
            connection.commit();
        }
        try (Connection connection = connect()) { check(INVOICES.find(connection, fixture.sessionId()).orElseThrow().policySnapshot().equals(policy.snapshot()), "policy persisted across connections"); }
    }

    private static void rollback() throws Exception {
        Fixture fixture = fixture("PARKED", "FAIL_WRITE", "OCCASIONAL", 7200);
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            boolean exists;
            try (ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='parking_simulation' AND trigger_name='billing_it_reject'")) {
                rows.next(); exists = rows.getInt(1) != 0;
            }
            if (!exists) statement.execute("""
                    CREATE TRIGGER parking_simulation.billing_it_reject BEFORE INSERT ON parking_simulation.billing_invoice
                    FOR EACH ROW BEGIN IF NEW.user_id = 'FAIL_WRITE' THEN
                      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Intentional integration-test write failure';
                    END IF; END
                    """);
            var event = nextEvent(connection, fixture.runId());
            boolean failed = false;
            try { process(connection, event); } catch (SQLException expected) { failed = true; }
            check(failed, "insertion failed in the database");
            check(sessionState(connection, fixture.sessionId()).equals("PARKED"), "session rolled back");
            check(spotStatus(connection, fixture.spotId()).equals("OCCUPIED"), "physical state rolled back");
            check(INVOICES.find(connection, fixture.sessionId()).isEmpty(), "no partial invoice");
            check(nextEvent(connection, fixture.runId()).id() == event.id(), "event still pending for retry");
        }
    }

    private static void ddlBoundary() throws Exception {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            boolean rejected = false;
            try { BillingSchema.initialize(connection); } catch (SQLException expected) { rejected = true; }
            check(rejected, "DDL rejected before it can implicitly commit"); connection.rollback();
        }
    }

    private static void professionalReview() throws Exception {
        Fixture fixture = fixture("PARKED", "OPERATOR", "PROFESSIONAL_TRANSPORT_OPERATOR", 86401);
        try (Connection connection = connect()) {
            process(connection, nextEvent(connection, fixture.runId()));
            Invoice invoice = INVOICES.find(connection, fixture.sessionId()).orElseThrow();
            check(invoice.quote().parkingAmount() == null && invoice.quote().requiresReview(), "undefined over-limit charge is not silently zero");
            check(invoice.quote().settlementRoute() == FeeQuote.SettlementRoute.REVIEW_REQUIRED, "review route persisted");
        }
    }

    private static void crashRecovery(boolean committed) throws Exception {
        Fixture fixture = fixture("PARKED", committed ? "CRASH_AFTER" : "CRASH_BEFORE", "OCCASIONAL", 7200);
        Path java = Paths.get(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        Process child = new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"),
                BillingIntegrationTest.class.getName(), committed ? "--crash-after" : "--crash-before", Long.toString(fixture.runId())).inheritIO().start();
        if (!child.waitFor(25, TimeUnit.SECONDS)) { child.destroyForcibly(); throw new AssertionError("Crash child timed out"); }
        check(child.exitValue() == (committed ? 28 : 27), "child halted without shutdown hooks");
        try (Connection connection = connect()) {
            if (committed) {
                check(sessionState(connection, fixture.sessionId()).equals("LEFT_SPOT"), "committed departure survives halt");
                check(countInvoices(connection, fixture.sessionId()) == 1, "committed invoice survives halt");
            } else {
                check(sessionState(connection, fixture.sessionId()).equals("PARKED"), "uncommitted departure rolled back after halt");
                check(countInvoices(connection, fixture.sessionId()) == 0, "uncommitted invoice rolled back after halt");
                process(connection, nextEvent(connection, fixture.runId()));
                check(countInvoices(connection, fixture.sessionId()) == 1, "replayed event issues exactly one invoice");
            }
        }
    }

    private static void crashWriter(String mode, long runId) throws Exception {
        Connection connection = connect(); connection.setAutoCommit(false);
        var event = nextEvent(connection, runId);
        new ParkingLifecycleSimulator(new BillingService(policy), null, null,
                    new org.example.device.SimulatedParkingSpotDevice(), new org.example.device.SimulatedExitGate(),
                    new org.example.simulation.demo.SimulatedPaymentGateway()).process(connection, run(connection, runId), event);
        if (mode.equals("--crash-after")) { acknowledge(connection, event); connection.commit(); Runtime.getRuntime().halt(28); }
        Runtime.getRuntime().halt(27);
    }

    private static void simulatorRegression() throws Exception {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            script(connection, "/parking-users.sql"); script(connection, "/parking-flights.sql");
            statement.execute("CREATE DATABASE IF NOT EXISTS billing_regression CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
        }
        MysqlAirportRepository repository = new MysqlAirportRepository(databaseUrl("billing_regression"), USER, PASSWORD);
        repository.initializeIfEmpty(BillingIntegrationTest::seedLayout);
        AirportConfiguration layout = repository.load();
        var forecast = new GateForecast(layout);
        // This assertion deliberately observes arrival #1; keep repeated suite runs independent.
        try (var playback = repository.openPlayback(layout, true); var connection = repository.openConnection()) {
            var preview = firstArrival(forecast, connection);
            check(preview.atBay() != null, "first arrival has a predicted bay and ETA");
            playback.step();
            var driving = firstArrival(forecast, connection);
            check(driving.status() == GateForecast.Status.DRIVING && Objects.equals(preview.bay(), driving.bay())
                    && Objects.equals(preview.atBay(), driving.atBay()),
                    "Gate ETA matches the scheduled parking event when the initial conditions hold");
        }
        repository.runSimulation(layout, 1000);
        long count;
        try (Connection connection = connect()) {
            count = regressionInvoiceCount(connection);
            check(count > 0, "existing simulator produced invoices");
            check(missingRegressionInvoices(connection) == 0, "every committed departure has an invoice");
            check(scalar(connection, """
                    SELECT COUNT(DISTINCT CASE
                        WHEN g.departure_flight IS NOT NULL THEN 'DEPARTURE'
                        WHEN g.arrival_flight IS NOT NULL THEN 'ARRIVAL'
                        WHEN g.destination_terminal IS NOT NULL THEN 'TERMINAL'
                        WHEN g.airline_code IS NOT NULL THEN 'AIRLINE' END)
                    FROM parking_simulation.sim_entry_gate g JOIN parking_simulation.sim_session s USING (session_id)
                    JOIN parking_simulation.sim_run r USING (run_id)
                    WHERE r.layout_database='billing_regression' AND g.crossed_at=s.arrived_at
                    """) == 4, "all four input types admit vehicles and record the actual gate crossing");
            check(scalar(connection, """
                    SELECT COUNT(*) FROM parking_simulation.sim_entry_gate g
                    JOIN parking_simulation.sim_session s USING (session_id) JOIN parking_simulation.sim_run r USING (run_id)
                    WHERE r.layout_database='billing_regression' AND g.crossed_at IS NOT NULL
                        AND g.destination_terminal IS NOT NULL AND g.destination_terminal<>s.terminal_id
                    """) == 0, "terminal-only capture resolves directly to the supplied terminal");
        }
        repository.runSimulation(repository.load(), 200);
        try (Connection connection = connect()) {
            check(regressionInvoiceCount(connection) >= count, "continuation retains issued invoices");
            check(missingRegressionInvoices(connection) == 0, "resumed simulator has no unbilled departures");
        }
    }

    private static GateForecast.Journey firstArrival(GateForecast forecast, Connection connection) throws SQLException {
        return forecast.read(connection, 5).journeys().stream()
                .filter(journey -> journey.number() == 1).findFirst().orElseThrow();
    }

    private static long regressionInvoiceCount(Connection connection) throws SQLException {
        return scalar(connection, "SELECT COUNT(*) FROM parking_simulation.billing_invoice i JOIN parking_simulation.sim_run r ON r.run_id=i.run_id WHERE r.layout_database='billing_regression'");
    }
    private static long missingRegressionInvoices(Connection connection) throws SQLException {
        return scalar(connection, "SELECT COUNT(*) FROM parking_simulation.sim_session s JOIN parking_simulation.sim_run r ON r.run_id=s.run_id LEFT JOIN parking_simulation.billing_invoice i ON i.session_id=s.session_id WHERE r.layout_database='billing_regression' AND s.billable_seconds IS NOT NULL AND i.session_id IS NULL");
    }

    private static void invoicePage() throws Exception {
        Fixture fixture = fixture("LEFT_SPOT", "VIEW", "OCCASIONAL", 7200);
        long issued = PARKED_AT + 90000;
        try (Connection connection = connect()) {
            try (var update = connection.prepareStatement("UPDATE parking_simulation.sim_session SET plate='VIEW_%!ONE' WHERE session_id=?")) {
                update.setLong(1, fixture.sessionId()); update.executeUpdate();
            }
            String airportId;
            try (var query = connection.prepareStatement("SELECT airport_id FROM parking_simulation.sim_run WHERE run_id=?")) {
                query.setLong(1, fixture.runId()); try (var rows = query.executeQuery()) { rows.next(); airportId = rows.getString(1); }
            }
            connection.setAutoCommit(false);
            new BillingService(policy).issue(connection, fixture.sessionId(), issued); connection.commit();
            connection.setAutoCommit(true);
            TariffPolicy euros = new TariffPolicy("DEMO-EUR", "EUR", "Separate-currency test", true,
                    policy.hourlyBands(), policy.dailyBands(), policy.weeklyPrice(), true, true);
            long subscriber = cloneInvoice(connection, fixture, 2, "VIEW-TWO-" + fixture.sessionId(), "SUBSCRIBER", 7200, euros, issued + 1);
            long review = cloneInvoice(connection, fixture, 3, "VIEW-THREE", "PROFESSIONAL_TRANSPORT_OPERATOR", 86401, policy, issued + 2);
            var all = new BillingView.Filter("", null, null, 0, 50);
            boolean rejected = false;
            try { INVOICES.readView(connection, airportId, issued + 2, all); } catch (SQLException expected) { rejected = true; }
            check(rejected, "page query requires a snapshot transaction");
            connection.setReadOnly(true); connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); connection.setAutoCommit(false);
            BillingView view = INVOICES.readView(connection, airportId, issued + 2, all);
            check(view.matchCount() == 3 && view.invoices().size() == 3, "only this airport's invoices");
            check(view.invoices().getFirst().context().sessionId() == review, "newest first");
            check(view.totals().size() == 2, "different currencies remain separate");
            var cny = view.totals().stream().filter(total -> total.currency().equals("CNY")).findFirst().orElseThrow();
            var eur = view.totals().stream().filter(total -> total.currency().equals("EUR")).findFirst().orElseThrow();
            check(cny.count() == 2 && cny.reviewCount() == 1 && cny.parkingAmount().toPlainString().equals("20.00"), "review amount is not treated as a paid zero");
            check(eur.parkingAmount().toPlainString().equals("16.00") && eur.discountAmount().toPlainString().equals("4.00"), "subscriber summary");
            check(INVOICES.readView(connection, airportId, issued - 1, all).matchCount() == 0, "no future invoices");
            check(INVOICES.readView(connection, airportId, issued, all).matchCount() == 1, "inclusive issue cutoff");
            var page = INVOICES.readView(connection, airportId, issued + 2, new BillingView.Filter("", null, null, 1, 1));
            check(page.matchCount() == 3 && page.invoices().getFirst().context().sessionId() == subscriber, "server paging retains matching summary");
            check(INVOICES.readView(connection, airportId, issued + 2, new BillingView.Filter("_%!", null, null, 0, 50)).matchCount() == 1, "search escapes SQL wildcard characters");
            var byId = INVOICES.readView(connection, airportId, issued + 2, new BillingView.Filter("#" + fixture.sessionId(), null, null, 0, 50));
            check(byId.matchCount() == 1 && byId.invoices().getFirst().context().sessionId() == fixture.sessionId(), "exact invoice ID does not also match plate digits");
            check(INVOICES.readView(connection, airportId, issued + 2, new BillingView.Filter("view-", User.UserType.SUBSCRIBER,
                    FeeQuote.SettlementRoute.AUTOMATIC_DEBIT, 0, 50)).matchCount() == 1, "combined case-insensitive filters");
            check(INVOICES.readView(connection, airportId, issued + 2, new BillingView.Filter("no-such-plate", null, null, 0, 50)).invoices().isEmpty(), "empty search");
            check(INVOICES.readView(connection, "UNKNOWN-AIRPORT", issued + 2, all).matchCount() == 0, "airport isolation");
            connection.commit(); connection.setCatalog("parking_simulation");
            check(INVOICES.readView(connection, airportId, issued + 2, all).matchCount() == 0, "layout database isolation");
            connection.commit();
        }
    }

    private static long cloneInvoice(Connection connection, Fixture fixture, int arrival, String plate, String category,
            long seconds, TariffPolicy tariff, long issued) throws SQLException {
        long session;
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_session (run_id,arrival_number,arrived_at,user_id,identity_ref,
                identity_verified,user_category,subscription_number,subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,
                electric,charging_required,accessible_required,expected_seconds,flight_id,terminal_id,spot_id,state,parked_at,left_spot_at,billable_seconds)
                SELECT run_id,?,arrived_at,user_id,identity_ref,identity_verified,?,subscription_number,subscription_valid,?,
                vehicle_type,width_cm,length_cm,height_cm,electric,charging_required,accessible_required,?,flight_id,terminal_id,spot_id,
                'LEFT_SPOT',?,?,? FROM parking_simulation.sim_session WHERE session_id=?
                """, Statement.RETURN_GENERATED_KEYS)) {
            insert.setInt(1, arrival); insert.setString(2, category); insert.setString(3, plate); insert.setLong(4, seconds);
            insert.setLong(5, PARKED_AT); insert.setLong(6, PARKED_AT + seconds); insert.setLong(7, seconds); insert.setLong(8, fixture.sessionId());
            insert.executeUpdate(); try (var keys = insert.getGeneratedKeys()) { keys.next(); session = keys.getLong(1); }
        }
        connection.setAutoCommit(false); new BillingService(tariff).issue(connection, session, issued);
        connection.commit(); connection.setAutoCommit(true); return session;
    }

    private static Fixture fixture(String state, String user, String category, long seconds) throws Exception {
        try (Connection connection = connect()) {
            String spot = airport.spots().keySet().stream().skip(spotIndex++).findFirst().orElseThrow();
            long runId;
            try (var insert = connection.prepareStatement("INSERT INTO parking_simulation.sim_run (layout_database,airport_id,seed,virtual_at,arrival_end_at) VALUES (DATABASE(),?,1,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                insert.setString(1, "BILL-" + UUID.randomUUID()); insert.setLong(2, PARKED_AT); insert.setLong(3, PARKED_AT + 864000);
                insert.executeUpdate(); try (var keys = insert.getGeneratedKeys()) { keys.next(); runId = keys.getLong(1); }
            }
            long flightId;
            try (var insert = connection.prepareStatement("INSERT INTO parking_simulation.sim_flight (run_id,flight_number,direction,scheduled_at,airline_code,terminal_id,remote_airport_code) VALUES (?,'BILL-TEST','DEPARTURE',?,'TEST','T1','REMOTE')", Statement.RETURN_GENERATED_KEYS)) {
                insert.setLong(1, runId); insert.setLong(2, PARKED_AT + 3600); insert.executeUpdate();
                try (var keys = insert.getGeneratedKeys()) { keys.next(); flightId = keys.getLong(1); }
            }
            long sessionId;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO parking_simulation.sim_session (run_id,arrival_number,arrived_at,user_id,identity_ref,
                    identity_verified,user_category,subscription_number,subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,
                    electric,charging_required,accessible_required,expected_seconds,flight_id,terminal_id,spot_id,state,parked_at,left_spot_at,billable_seconds)
                    VALUES (?,1,?,?,'TEST-ID',TRUE,?,'TEST-SUB',TRUE,?,'CAR',180,450,160,FALSE,FALSE,FALSE,?,?,'T1',?,?,?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS)) {
                insert.setLong(1, runId); insert.setLong(2, PARKED_AT - 90); insert.setString(3, user); insert.setString(4, category);
                insert.setString(5, "BILL-" + UUID.randomUUID().toString().substring(0, 12)); insert.setLong(6, seconds);
                insert.setLong(7, flightId); insert.setString(8, spot); insert.setString(9, state);
                insert.setObject(10, state.equals("PENDING") ? null : PARKED_AT);
                insert.setObject(11, state.equals("LEFT_SPOT") ? PARKED_AT + seconds : null);
                insert.setObject(12, state.equals("LEFT_SPOT") ? seconds : null);
                insert.executeUpdate(); try (var keys = insert.getGeneratedKeys()) { keys.next(); sessionId = keys.getLong(1); }
            }
            try (var update = connection.prepareStatement("UPDATE mia_parking_spot SET status=? WHERE spot_id=?")) {
                update.setString(1, state.equals("PENDING") ? "PENDING" : state.equals("LEFT_SPOT") ? "AVAILABLE" : "OCCUPIED");
                update.setString(2, spot); update.executeUpdate();
            }
            if (!state.equals("LEFT_SPOT")) SimulationRunner.enqueue(connection, runId, state.equals("PENDING") ? PARKED_AT : PARKED_AT + seconds,
                    state.equals("PENDING") ? SimulationRunner.EventType.PARK : SimulationRunner.EventType.LEAVE_SPOT, 1);
            return new Fixture(runId, sessionId, spot);
        }
    }

    private static SimulationRunner.Event nextEvent(Connection connection, long runId) throws SQLException {
        try (var query = connection.prepareStatement("SELECT event_id,executes_at,event_type,reference_number FROM parking_simulation.sim_event WHERE run_id=? AND NOT processed ORDER BY executes_at,event_id LIMIT 1")) {
            query.setLong(1, runId); try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SQLException("No pending event");
                return new SimulationRunner.Event(rows.getLong(1), rows.getLong(2), SimulationRunner.EventType.valueOf(rows.getString(3)), rows.getLong(4));
            }
        }
    }
    private static SimulationRunner.Run run(Connection connection, long runId) throws SQLException {
        try (var query = connection.prepareStatement("SELECT seed,virtual_at,arrival_end_at FROM parking_simulation.sim_run WHERE run_id=?")) {
            query.setLong(1, runId); try (var rows = query.executeQuery()) { rows.next(); return new SimulationRunner.Run(runId, rows.getLong(1), rows.getLong(2), rows.getLong(3)); }
        }
    }
    private static void process(Connection connection, SimulationRunner.Event event) throws SQLException {
        connection.setAutoCommit(false);
        try {
            long runId;
            try (var query = connection.prepareStatement("SELECT run_id FROM parking_simulation.sim_event WHERE event_id=?")) {
                query.setLong(1, event.id()); try (var rows = query.executeQuery()) { rows.next(); runId = rows.getLong(1); }
            }
            new ParkingLifecycleSimulator(new BillingService(policy), null, null,
                    new org.example.device.SimulatedParkingSpotDevice(), new org.example.device.SimulatedExitGate(),
                    new org.example.simulation.demo.SimulatedPaymentGateway()).process(connection, run(connection, runId), event);
            acknowledge(connection, event); connection.commit();
        } catch (SQLException | RuntimeException e) { connection.rollback(); throw e; }
        finally { connection.setAutoCommit(true); }
    }
    private static void acknowledge(Connection connection, SimulationRunner.Event event) throws SQLException {
        try (var update = connection.prepareStatement("UPDATE parking_simulation.sim_event SET processed=TRUE WHERE event_id=?")) { update.setLong(1, event.id()); update.executeUpdate(); }
    }
    private static long countInvoices(Connection connection, long session) throws SQLException { return scalar(connection, "SELECT COUNT(*) FROM parking_simulation.billing_invoice WHERE session_id=" + session); }
    private static String sessionState(Connection connection, long session) throws SQLException {
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT state FROM parking_simulation.sim_session WHERE session_id=" + session)) { rows.next(); return rows.getString(1); }
    }
    private static String spotStatus(Connection connection, String spot) throws SQLException {
        try (var query = connection.prepareStatement("SELECT status FROM mia_parking_spot WHERE spot_id=?")) { query.setString(1, spot); try (var rows = query.executeQuery()) { rows.next(); return rows.getString(1); } }
    }
    private static long scalar(Connection connection, String sql) throws SQLException { try (var query = connection.createStatement(); var rows = query.executeQuery(sql)) { rows.next(); return rows.getLong(1); } }
    private static void script(Connection connection, String resource) throws IOException, SQLException {
        try (var input = BillingIntegrationTest.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing test resource " + resource);
            try (var command = connection.createStatement()) {
                for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) command.execute(sql);
            }
        }
    }
    private static void check(boolean result, String message) { if (!result) throw new AssertionError(message); }
    private static void run(String label, Checked action) throws Exception { action.run(); passed++; System.out.println("PASS " + label); }
    private interface Checked { void run() throws Exception; }
    private record Fixture(long runId, long sessionId, String spotId) { }
}
