package org.example.settlement.demo;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import org.example.billing.BillingSchema;
import org.example.billing.BillingService;
import org.example.billing.TariffPolicy;
import org.example.model.User.UserType;
import org.example.settlement.SettlementSchema;

/** Fixture writer restricted to explicitly owned, isolated demo/test servers. Never use on the airport runtime. */
public final class DemoData {
    public static final String DATABASE = "settlement_demo", AIRPORT = "DEMO";
    public static final long START = Instant.parse("2026-12-31T23:59:50Z").getEpochSecond();
    private DemoData() { }

    public static void verifyServer(Connection c, String expectedDataDirectory) throws SQLException, IOException {
        if (expectedDataDirectory == null) throw new IllegalArgumentException("An explicit isolated data directory is required");
        Path expected = Path.of(expectedDataDirectory).toRealPath();
        if (!expected.endsWith(Path.of("target", "settlement-demo", "data")) && !expected.endsWith(Path.of("target", "settlement-it", "data")))
            throw new IllegalArgumentException("Demo/test data directory must end in target/settlement-demo/data or target/settlement-it/data");
        try (var q = c.createStatement(); var rows = q.executeQuery("SELECT @@datadir")) {
            rows.next(); if (!Path.of(rows.getString(1)).toRealPath().equals(expected)) throw new IllegalArgumentException("Server data directory mismatch");
        }
    }

    public static void initialize(Connection c, String directory, boolean seed) throws SQLException, IOException {
        verifyServer(c, directory);
        if (!c.getAutoCommit()) throw new SQLException("Fixture setup needs autocommit");
        boolean exists;
        try (var q = c.createStatement(); var rows = q.executeQuery("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='parking_simulation'")) {
            rows.next(); exists = rows.getInt(1) > 0;
        }
        if (exists) {
            try (var q = c.createStatement(); var rows = q.executeQuery("SELECT marker FROM settlement_demo.demo_owner")) {
                if (!rows.next() || !rows.getString(1).equals("additive-settlement-demo-only")) throw new SQLException("Existing server is not owned by this demo/test");
            }
        }
        try (var q = c.createStatement()) {
            q.execute("CREATE DATABASE IF NOT EXISTS settlement_demo CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
            q.execute("CREATE TABLE IF NOT EXISTS settlement_demo.demo_owner (marker VARCHAR(80) PRIMARY KEY)");
            q.execute("INSERT IGNORE INTO settlement_demo.demo_owner VALUES ('additive-settlement-demo-only')");
        }
        c.setCatalog(DATABASE);
        script(c, "/simulation-schema.sql"); BillingSchema.initialize(c); SettlementSchema.initialize(c);
        if (run(c) == 0) newRun(c);
        if (seed && scalar(c, "SELECT COUNT(*) FROM parking_simulation.billing_invoice WHERE run_id=" + run(c)) == 0) {
            long ordinary = session(c, "DEMO-OCCASIONAL", "DEMO-001", UserType.OCCASIONAL, 7210, true, false);
            fine(c, ordinary, "PARKING_OVERTIME", new BigDecimal("50.00"), "CNY", false);
            session(c, "DEMO-SUBSCRIBER", "DEMO-002", UserType.SUBSCRIBER, 7200, true, true);
            session(c, "DEMO-AIRPORT", "DEMO-003", UserType.AIRPORT_EMPLOYEE, 7200, true, false);
            session(c, "DEMO-AIRLINE", "DEMO-004", UserType.AIRLINE_STAFF, 7200, true, false);
            session(c, "DEMO-TRANSPORT", "DEMO-005", UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 7200, true, true);
            session(c, "DEMO-REVIEW", "DEMO-006", UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86401, true, true);
            long corrected = session(c, "DEMO-CORRECTED", "DEMO-007", UserType.OCCASIONAL, 3600, true, false);
            fine(c, corrected, "UNAUTHORIZED_PARKING", new BigDecimal("100.00"), "CNY", true);
        }
    }

    public static long newRun(Connection c) throws SQLException {
        try (var q = c.prepareStatement("INSERT INTO parking_simulation.sim_run (layout_database,airport_id,seed,virtual_at,arrival_end_at) VALUES (DATABASE(),'DEMO',1,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            q.setLong(1, START); q.setLong(2, START + 86400); q.executeUpdate();
            try (var keys = q.getGeneratedKeys()) { keys.next(); return keys.getLong(1); }
        }
    }
    public static long run(Connection c) throws SQLException {
        return scalar(c, "SELECT COALESCE(MAX(run_id),0) FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id='DEMO'");
    }
    public static long now(Connection c) throws SQLException { return scalar(c, "SELECT virtual_at FROM parking_simulation.sim_run WHERE run_id=" + run(c)); }

    public static void advance(Connection c, String directory, long seconds) throws SQLException, IOException {
        verifyServer(c, directory);
        if (!DATABASE.equals(c.getCatalog()) || seconds < 1 || seconds > 86400) throw new IllegalArgumentException("Invalid demo clock advance");
        try (var q = c.prepareStatement("UPDATE parking_simulation.sim_run SET virtual_at=virtual_at+? WHERE run_id=?")) {
            q.setLong(1, seconds); q.setLong(2, run(c)); q.executeUpdate();
        }
    }

    public static long session(Connection c, String user, String plate, UserType category, long seconds, boolean verified, boolean subscribed)
            throws SQLException, IOException {
        long run = run(c), left = now(c) - 10;
        long arrival = scalar(c, "SELECT COALESCE(MAX(arrival_number),0)+1 FROM parking_simulation.sim_session WHERE run_id=" + run);
        long flight;
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.sim_flight (run_id,flight_number,direction,scheduled_at,airline_code,terminal_id,remote_airport_code)
                VALUES (?,?,'DEPARTURE',?,'DEMO','T1','REMOTE')
                """, Statement.RETURN_GENERATED_KEYS)) {
            q.setLong(1, run); q.setString(2, "DEMO-" + arrival); q.setLong(3, left + 3600); q.executeUpdate();
            try (var keys = q.getGeneratedKeys()) { keys.next(); flight = keys.getLong(1); }
        }
        long session;
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.sim_session (run_id,arrival_number,arrived_at,user_id,identity_ref,identity_verified,
                user_category,subscription_number,subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,electric,
                charging_required,accessible_required,expected_seconds,flight_id,terminal_id,spot_id,state,parked_at,left_spot_at,billable_seconds)
                VALUES (?,?,?,?,?,?,?,'DEMO-SUB',?,?,'CAR',180,450,160,FALSE,FALSE,FALSE,?,?,'T1',?,'LEFT_SPOT',?,?,?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            q.setLong(1, run); q.setLong(2, arrival); q.setLong(3, left - seconds - 60); q.setString(4, user); q.setString(5, "DEMO-ID");
            q.setBoolean(6, verified); q.setString(7, category.name()); q.setBoolean(8, subscribed); q.setString(9, plate);
            q.setLong(10, seconds); q.setLong(11, flight); q.setString(12, "DEMO-BAY-" + arrival);
            q.setLong(13, left - seconds); q.setLong(14, left); q.setLong(15, seconds); q.executeUpdate();
            try (var keys = q.getGeneratedKeys()) { keys.next(); session = keys.getLong(1); }
        }
        c.setAutoCommit(false);
        try { new BillingService(TariffPolicy.loadDefault()).issue(c, session, left); c.commit(); }
        catch (SQLException | RuntimeException error) { c.rollback(); throw error; }
        finally { c.setAutoCommit(true); }
        return session;
    }

    public static void fine(Connection c, long session, String type, BigDecimal amount, String currency, boolean resolved) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.sim_violation
                (run_id,arrival_number,violation_type,detected_at,resolved_at,observed_plate,assigned_spot_id,observed_spot_id,penalty_amount,currency)
                SELECT run_id,arrival_number,?,left_spot_at,?,plate,spot_id,spot_id,?,? FROM parking_simulation.sim_session WHERE session_id=?
                """)) {
            q.setString(1, type); q.setObject(2, resolved ? now(c) : null); q.setBigDecimal(3, amount); q.setString(4, currency); q.setLong(5, session); q.executeUpdate();
        }
    }
    private static long scalar(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getLong(1); }
    }
    private static void script(Connection c, String name) throws SQLException, IOException {
        try (var input = DemoData.class.getResourceAsStream(name); var q = c.createStatement()) {
            if (input == null) throw new IOException("Missing " + name);
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) q.execute(sql);
        }
    }
}
