/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.integration;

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
import org.example.persistence.MysqlAirportRepository;

public final class SettlementTestData {
    public static final String DATABASE = "mia_parking", AIRPORT = "MIA";
    public static final long START = Instant.parse("2026-12-31T23:59:50Z").getEpochSecond();
    private SettlementTestData() { }

    public static void verifyServer(Connection c, String expectedDataDirectory) throws SQLException, IOException {
        if (expectedDataDirectory == null) throw new IllegalArgumentException("An explicit isolated data directory is required");
        Path expected = Path.of(expectedDataDirectory).toRealPath();
        if (!expected.endsWith(Path.of("target", "settlement-it", "data")))
            throw new IllegalArgumentException("Test data directory must end in target/settlement-it/data");
        try (var q = c.createStatement(); var rows = q.executeQuery("SELECT @@datadir")) {
            rows.next(); if (!Path.of(rows.getString(1)).toRealPath().equals(expected)) throw new IllegalArgumentException("Server data directory mismatch");
        }
    }

    public static void initialize(Connection c, String directory) throws SQLException, IOException {
        verifyServer(c, directory);
        if (!c.getAutoCommit()) throw new SQLException("Fixture setup needs autocommit");
        boolean exists;
        try (var q = c.createStatement(); var rows = q.executeQuery("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='parking_simulation'")) {
            rows.next(); exists = rows.getInt(1) > 0;
        }
        if (exists) {
            try (var q = c.createStatement(); var rows = q.executeQuery("SELECT marker FROM mia_parking.settlement_test_owner")) {
                if (!rows.next() || !rows.getString(1).equals("mia-settlement-tests")) throw new SQLException("Existing server is not owned by the MIA settlement tests");
            }
        }
        try (var q = c.createStatement()) {
            q.execute("CREATE DATABASE IF NOT EXISTS mia_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
            q.execute("CREATE TABLE IF NOT EXISTS mia_parking.settlement_test_owner (marker VARCHAR(80) PRIMARY KEY)");
            q.execute("INSERT IGNORE INTO mia_parking.settlement_test_owner VALUES ('mia-settlement-tests')");
        }
        c.setCatalog(DATABASE);
        script(c, "/simulation-schema.sql"); BillingSchema.initialize(c); SettlementSchema.initialize(c);
        if (run(c) == 0) newRun(c);
        var url = c.getMetaData().getURL().replace("/?", "/" + DATABASE + "?");
        var repository = new MysqlAirportRepository(url, "root", "");
        repository.initializeIfEmpty(MiaIntegrationFixture::loadLayout);
        // These service tests drive the payment operations and clock directly.
        System.setProperty("parking.localAutomaticSettlement", "false");
        System.setProperty("parking.localAccessibility", "false");
    }

    public static long newRun(Connection c) throws SQLException {
        try (var q = c.prepareStatement("INSERT INTO parking_simulation.sim_run (layout_database,airport_id,seed,virtual_at,arrival_end_at) VALUES (DATABASE(),'MIA',1,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            q.setLong(1, START); q.setLong(2, START + 86400); q.executeUpdate();
            try (var keys = q.getGeneratedKeys()) { keys.next(); return keys.getLong(1); }
        }
    }
    public static long run(Connection c) throws SQLException {
        return scalar(c, "SELECT COALESCE(MAX(run_id),0) FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id='MIA'");
    }
    public static long now(Connection c) throws SQLException { return scalar(c, "SELECT virtual_at FROM parking_simulation.sim_run WHERE run_id=" + run(c)); }

    public static void advance(Connection c, String directory, long seconds) throws SQLException, IOException {
        verifyServer(c, directory);
        if (!DATABASE.equals(c.getCatalog()) || seconds < 1 || seconds > 86400) throw new IllegalArgumentException("Invalid test clock advance");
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
                VALUES (?,?,'DEPARTURE',?,'TEST','T1','REMOTE')
                """, Statement.RETURN_GENERATED_KEYS)) {
            q.setLong(1, run); q.setString(2, "TEST-" + arrival); q.setLong(3, left + 3600); q.executeUpdate();
            try (var keys = q.getGeneratedKeys()) { keys.next(); flight = keys.getLong(1); }
        }
        String spot;
        try (var q = c.createStatement(); var rows = q.executeQuery("""
                SELECT MIN(spot_id) FROM mia_parking_spot WHERE spot_type='GENERAL' AND vehicle_type='CAR'
                """)) {
            rows.next();
            spot = rows.getString(1);
        }
        long session;
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.sim_session (run_id,arrival_number,arrived_at,user_id,identity_ref,identity_verified,
                user_category,subscription_number,subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,electric,
                charging_required,accessible_required,expected_seconds,flight_id,terminal_id,spot_id,state,parked_at,left_spot_at,billable_seconds)
                VALUES (?,?,?,?,?,?,?,'TEST-SUB',?,?,'CAR',180,450,160,FALSE,FALSE,FALSE,?,?,'T1',?,'LEFT_SPOT',?,?,?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            q.setLong(1, run); q.setLong(2, arrival); q.setLong(3, left - seconds - 60); q.setString(4, user); q.setString(5, "TEST-ID");
            q.setBoolean(6, verified); q.setString(7, category.name()); q.setBoolean(8, subscribed); q.setString(9, plate);
            q.setLong(10, seconds); q.setLong(11, flight); q.setString(12, spot);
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
        try (var input = SettlementTestData.class.getResourceAsStream(name); var q = c.createStatement()) {
            if (input == null) throw new IOException("Missing " + name);
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) q.execute(sql);
        }
    }
}
