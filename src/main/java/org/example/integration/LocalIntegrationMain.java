package org.example.integration;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import org.example.config.AirportLayoutGenerator;
import org.example.config.AirportXmlLoader;
import org.example.model.AirportConfiguration;
import org.example.model.User.UserType;
import org.example.persistence.MysqlAirportRepository;
import org.example.settlement.demo.DemoData;
import org.example.ui.AirportDashboard;

/** Starts the teammate dashboard on a separately owned local database, with synthetic samples only. */
public final class LocalIntegrationMain {
    private LocalIntegrationMain() { }
    public record Prepared(MysqlAirportRepository repository, AirportConfiguration airport) { }

    public static void main(String[] args) throws Exception {
        System.setProperty("parking.localSettlement", "true");
        String url = required("SETTLEMENT_URL"), directory = required("SETTLEMENT_DEMO_DATADIR");
        Prepared prepared = prepare(url, directory);
        AirportDashboard.open(prepared.airport(), prepared.repository());
    }

    public static Prepared prepare(String url, String directory) throws Exception {
        System.setProperty("parking.localSettlement", "true");
        System.setProperty("parking.localMaintenance", "true");
        System.setProperty("parking.localAutomaticSettlement", "true");
        System.setProperty("parking.localSecurityOperations", "true");
        System.setProperty("parking.localAccessibility", "true");
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (var c = DriverManager.getConnection(url, "root", "")) {
            verify(c, directory);
            boolean simulationExists = scalar(c, "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='parking_simulation'") > 0;
            if (simulationExists) {
                try (var q = c.createStatement(); var r = q.executeQuery("SELECT marker FROM settlement_demo.integration_owner")) {
                    if (!r.next() || !r.getString(1).equals("local-airport-payment-copy")) throw new SQLException("This server is not owned by the integration experiment");
                }
            }
            try (var q = c.createStatement()) {
                q.execute("CREATE DATABASE IF NOT EXISTS settlement_demo CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
                q.execute("CREATE TABLE IF NOT EXISTS settlement_demo.integration_owner (marker VARCHAR(80) PRIMARY KEY)");
                q.execute("INSERT IGNORE INTO settlement_demo.integration_owner VALUES ('local-airport-payment-copy')");
            }
            if (scalar(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='parking_users' AND table_name='user_profile'") == 0) script(c, "/parking-users.sql");
            if (scalar(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='parking_flights' AND table_name='flight_template'") == 0) script(c, "/parking-flights.sql");
        }
        String selectedUrl = url.replace("/?", "/settlement_demo?");
        if (selectedUrl.equals(url)) throw new IllegalArgumentException("Use a raw JDBC server URL ending in /?options");
        var repository = new MysqlAirportRepository(selectedUrl, "root", "");
        repository.initializeIfEmpty(() -> {
            try (var input = LocalIntegrationMain.class.getResourceAsStream("/harbor-airport.xml")) {
                var hia = new AirportLayoutGenerator().generate(new AirportXmlLoader().load(input));
                return new AirportConfiguration("DEMO", "HIA layout — local payment integration", hia.settings(),
                        hia.terminals(), hia.zones(), hia.lanes(), hia.spots(), hia.walkingDistancesBySpot());
            }
        });
        var airport = repository.load();
        try (var playback = repository.openPlayback(airport)) { /* initialize durable run; keep it paused */ }
        try (var c = repository.openConnection()) {
            seed(c, airport);
        }
        return new Prepared(repository, airport);
    }

    public static long sample(Connection c, AirportConfiguration airport, String user, String plate, UserType type,
                              long seconds, boolean validSubscription, int slot) throws Exception {
        long run = DemoData.run(c), left = DemoData.now(c) - 10;
        long arrival = scalar(c, "SELECT LEAST(COALESCE(MIN(arrival_number),0),-1000000)-1 FROM parking_simulation.sim_session WHERE run_id=" + run);
        String spot = airport.spots().keySet().stream().skip(Math.floorMod(slot, airport.spots().size())).findFirst().orElseThrow();
        String terminal = airport.terminals().keySet().iterator().next();
        c.setAutoCommit(false);
        try {
            long flight, id;
            try (var q = c.prepareStatement("""
                    INSERT INTO parking_simulation.sim_flight (run_id,flight_number,direction,scheduled_at,airline_code,terminal_id,remote_airport_code)
                    VALUES (?,?,'DEPARTURE',?,'DEMO',?,'REMOTE')
                    """, Statement.RETURN_GENERATED_KEYS)) {
                q.setLong(1, run); q.setString(2, "L-" + UUID.randomUUID().toString().substring(0, 10));
                q.setLong(3, left + 3600); q.setString(4, terminal); q.executeUpdate();
                try (var keys = q.getGeneratedKeys()) { keys.next(); flight = keys.getLong(1); }
            }
            try (var q = c.prepareStatement("""
                    INSERT INTO parking_simulation.sim_session (run_id,arrival_number,arrived_at,user_id,identity_ref,identity_verified,
                    user_category,subscription_number,subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,electric,
                    charging_required,accessible_required,expected_seconds,flight_id,terminal_id,spot_id,state,parked_at,left_spot_at,billable_seconds)
                    VALUES (?,?,?,?,? ,TRUE,?,?,?,?, 'CAR',180,450,160,FALSE,FALSE,FALSE,?,?,?,?,'LEFT_SPOT',?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS)) {
                q.setLong(1, run); q.setLong(2, arrival); q.setLong(3, left - seconds - 60);
                q.setString(4, user); q.setString(5, "LOCAL-ID"); q.setString(6, type.name()); q.setString(7, validSubscription ? "LOCAL-SUB" : null);
                q.setBoolean(8, validSubscription); q.setString(9, plate); q.setLong(10, seconds); q.setLong(11, flight);
                q.setString(12, terminal); q.setString(13, spot); q.setLong(14, left - seconds); q.setLong(15, left); q.setLong(16, seconds);
                q.executeUpdate(); try (var keys = q.getGeneratedKeys()) { keys.next(); id = keys.getLong(1); }
            }
            new org.example.billing.BillingService(org.example.billing.TariffPolicy.loadDefault()).issue(c, id, left);
            try (var q = c.prepareStatement("INSERT INTO parking_simulation.sim_event(run_id,executes_at,event_type,reference_number) VALUES (?,?,'EXIT',?)")) {
                q.setLong(1, run); q.setLong(2, DemoData.now(c) + 1); q.setLong(3, arrival); q.executeUpdate();
            }
            c.commit(); return id;
        } catch (Exception error) { c.rollback(); throw error; }
        finally { c.setAutoCommit(true); }
    }

    private static long seedSample(Connection c, AirportConfiguration airport, String user, String plate, UserType type,
                                   long seconds, boolean subscribed, int slot) throws Exception {
        try (var q = c.prepareStatement("SELECT session_id FROM parking_simulation.sim_session WHERE run_id=? AND plate=?")) {
            q.setLong(1, DemoData.run(c)); q.setString(2, plate);
            try (var r = q.executeQuery()) { if (r.next()) return r.getLong(1); }
        }
        return sample(c, airport, user, plate, type, seconds, subscribed, slot);
    }

    private static void seed(Connection c, AirportConfiguration airport) throws Exception {
        long ordinary = seedSample(c, airport, "LOCAL-OCCASIONAL", "LOCAL-001", UserType.OCCASIONAL, 7210, false, 0);
        if (scalar(c, "SELECT COUNT(*) FROM parking_simulation.sim_violation WHERE run_id=" + DemoData.run(c) + " AND arrival_number=(SELECT arrival_number FROM parking_simulation.sim_session WHERE session_id=" + ordinary + ")") == 0) DemoData.fine(c, ordinary, "PARKING_OVERTIME", new BigDecimal("50.00"), "CNY", false);
        seedSample(c, airport, "LOCAL-SUBSCRIBER", "LOCAL-002", UserType.SUBSCRIBER, 7200, true, 1);
        seedSample(c, airport, "LOCAL-AIRPORT", "LOCAL-003", UserType.AIRPORT_EMPLOYEE, 7200, false, 2);
        seedSample(c, airport, "LOCAL-AIRLINE", "LOCAL-004", UserType.AIRLINE_STAFF, 7200, false, 3);
        seedSample(c, airport, "LOCAL-TRANSPORT", "LOCAL-005", UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 7200, true, 4);
        seedSample(c, airport, "LOCAL-REVIEW", "LOCAL-006", UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86401, true, 5);
        long corrected = seedSample(c, airport, "LOCAL-CORRECTED", "LOCAL-007", UserType.OCCASIONAL, 3600, false, 6);
        if (scalar(c, "SELECT COUNT(*) FROM parking_simulation.sim_violation WHERE run_id=" + DemoData.run(c) + " AND arrival_number=(SELECT arrival_number FROM parking_simulation.sim_session WHERE session_id=" + corrected + ")") == 0) DemoData.fine(c, corrected, "UNAUTHORIZED_PARKING", new BigDecimal("100.00"), "CNY", true);
    }

    public static void verify(Connection c, String directory) throws Exception {
        Path expected = Path.of(directory).toRealPath();
        if (!expected.endsWith(Path.of("target", "settlement-demo", "data")) && !expected.endsWith(Path.of("target", "integration-it", "data")))
            throw new SQLException("Use an isolated local integration data directory");
        try (var q = c.createStatement(); var r = q.executeQuery("SELECT @@datadir")) {
            r.next(); if (!Path.of(r.getString(1)).toRealPath().equals(expected)) throw new SQLException("Integration server data directory mismatch");
        }
    }
    private static long scalar(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var r = q.executeQuery(sql)) { r.next(); return r.getLong(1); }
    }
    private static void script(Connection c, String resource) throws Exception {
        try (var input = LocalIntegrationMain.class.getResourceAsStream(resource); var q = c.createStatement()) {
            if (input == null) throw new IOException("Missing " + resource);
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) q.execute(sql);
        }
    }
    private static String required(String name) {
        String value = System.getenv(name); if (value == null || value.isBlank()) throw new IllegalArgumentException("Set " + name); return value;
    }
}
