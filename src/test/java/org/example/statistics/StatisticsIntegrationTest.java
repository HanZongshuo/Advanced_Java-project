/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.statistics;

import static org.example.statistics.ParkingStatistics.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.example.integration.MiaIntegrationFixture;
import org.example.model.*;
import org.example.model.ParkingSpot.*;
import org.example.persistence.MysqlAirportRepository;

/** Actual MySQL source projections, scoped to a fixture airport on the integration-it server. */
public final class StatisticsIntegrationTest {
    private static final long BASE = Instant.parse("2026-12-01T00:00:00Z").getEpochSecond();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);
    private static final String DATABASE = "statistics_fixture", AIRPORT = "STATISTICS";
    private static MysqlAirportRepository repository;
    private static StatisticsService service;
    private static int scenarios, checks;
    private static long sequence;
    public static void main(String[] args) throws Exception {
        String url = System.getenv("SETTLEMENT_TEST_URL"), directory = System.getenv("SETTLEMENT_TEST_DATADIR");
        if (directory == null || !java.nio.file.Path.of(directory).endsWith(java.nio.file.Path.of("target", "integration-it", "data"))) throw new IllegalStateException("Use an owned integration-it instance");
        MiaIntegrationFixture.prepare(url, directory);
        try (var c = DriverManager.getConnection(url, "root", ""); var q = c.createStatement()) { MiaIntegrationFixture.verify(c, directory); q.execute("CREATE DATABASE IF NOT EXISTS " + DATABASE); }
        repository = new MysqlAirportRepository(url.replace("/?", "/" + DATABASE + "?"), "root", ""); repository.initializeIfEmpty(StatisticsIntegrationTest::layout);
        service = new StatisticsService(repository::openConnection, AIRPORT);
        test("stored parking intervals, carry-in, pending arrivals and completed trip averages", StatisticsIntegrationTest::normal);
        test("wrong-bay presence uses the observed physical zone before relocation", StatisticsIntegrationTest::wrongBay);
        test("run, airport and layout scope prevent cross-contamination", StatisticsIntegrationTest::scope);
        test("historical bay baseline fixes report capacity and discloses missing data", StatisticsIntegrationTest::baseline);
        test("recreated service reads identical persistent results without writes", StatisticsIntegrationTest::readOnly);
        System.out.println("PASS statistics MySQL: " + scenarios + " scenarios / " + checks + " assertions");
    }
    @FunctionalInterface private interface Test { void run() throws Exception; }
    private static void test(String name, Test work) throws Exception { work.run(); scenarios++; System.out.println("PASS " + name); }
    private static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    private static AirportConfiguration layout() {
        var spots = new TreeMap<String, ParkingSpot>();
        for (String id : List.of("A1", "A2", "B1")) spots.put(id, new ParkingSpot(id, SpotType.GENERAL, Vehicle.VehicleType.CAR, false, false, SpotStatus.AVAILABLE));
        return new AirportConfiguration(AIRPORT, "Statistics fixture", new AirportConfiguration.Settings(80, 90),
                Map.of("T1", new Terminal("T1", "Terminal 1"), "T2", new Terminal("T2", "Terminal 2")),
                Map.of("A", new ParkingZone("A", "Zone A", List.of("A1", "A2")), "B", new ParkingZone("B", "Zone B", List.of("B1"))),
                Map.of("LA", new ParkingLane("LA", "A", List.of("A1", "A2")), "LB", new ParkingLane("LB", "B", List.of("B1"))), spots, Map.of());
    }
    private static long run(String airport) throws Exception {
        try (var c = repository.openConnection()) {
            long id;
            try (var q = c.prepareStatement("INSERT INTO parking_simulation.sim_run(layout_database,airport_id,seed,virtual_at,arrival_end_at) VALUES (DATABASE(),?,1,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                q.setString(1, airport); q.setLong(2, BASE + 7200); q.setLong(3, BASE + 86400); q.executeUpdate();
                try (var r = q.getGeneratedKeys()) { r.next(); id = r.getLong(1); }
            }
            sql("INSERT INTO parking_simulation.sim_event(run_id,executes_at,event_type,reference_number,processed) VALUES (?,?,'ARRIVAL',0,TRUE)", id, BASE);
            sql("INSERT INTO parking_simulation.sim_spot_baseline(run_id,spot_id,status) SELECT ?,spot_id,status FROM mia_parking_spot", id);
            return id;
        }
    }
    private static long session(long run, String spot, String terminal, long arrived, Long parked, Long left, Long exited, String state) throws Exception {
        try (var c = repository.openConnection()) {
            long flight;
            try (var q = c.prepareStatement("INSERT INTO parking_simulation.sim_flight(run_id,flight_number,direction,scheduled_at,airline_code,terminal_id,remote_airport_code) VALUES (?,?,'DEPARTURE',?,'TEST',?,'OTHER')", Statement.RETURN_GENERATED_KEYS)) {
                q.setLong(1, run); q.setString(2, "ST-" + (++sequence)); q.setLong(3, BASE + 86400); q.setString(4, terminal); q.executeUpdate();
                try (var r = q.getGeneratedKeys()) { r.next(); flight = r.getLong(1); }
            }
            try (var q = c.prepareStatement("""
                    INSERT INTO parking_simulation.sim_session(run_id,arrival_number,arrived_at,user_id,identity_ref,identity_verified,user_category,
                    subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,electric,charging_required,accessible_required,
                    expected_seconds,flight_id,terminal_id,spot_id,state,parked_at,left_spot_at,exited_at)
                    VALUES (?,?,?,'STAT-USER','STAT-ID',TRUE,'OCCASIONAL',FALSE,?,'CAR',180,450,160,FALSE,FALSE,FALSE,3600,?,?,?,?,?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS)) {
                q.setLong(1, run); q.setLong(2, sequence); q.setLong(3, arrived); q.setString(4, "STAT-" + sequence); q.setLong(5, flight);
                q.setString(6, terminal); q.setString(7, spot); q.setString(8, state); q.setObject(9, parked); q.setObject(10, left); q.setObject(11, exited);
                q.executeUpdate(); try (var r = q.getGeneratedKeys()) { r.next(); return r.getLong(1); }
            }
        }
    }
    private static Report report(long run, String zone) throws Exception { return service.report(new Request(run, DAY, DAY, zone, OccupancyPeriod.HOUR, VisitPeriod.DAY)); }
    private static void normal() throws Exception {
        long run = run(AIRPORT);
        session(run, "A1", "T1", BASE - 100, BASE, BASE + 3600, BASE + 3720, "EXITED");
        session(run, "A2", "T2", BASE + 1700, BASE + 1800, BASE + 5400, BASE + 5520, "EXITED");
        session(run, "B1", "T2", BASE - 100, BASE, null, null, "PARKED");
        session(run, "B1", "T2", BASE + 100, null, null, null, "PENDING");
        session(run, null, "T1", BASE + 100, null, null, null, "REJECTED");
        Report r = report(run, "");
        check(r.capacity() == 3 && r.occupiedSeconds() == 14400, "bay-seconds read from persisted sessions");
        check(r.averageOccupancy().toPlainString().equals("66.6667") && r.peak() == 3, "correct capacity and peak");
        check(r.visits() == 2, "admitted arrivals in range; carry-in and rejected excluded");
        check(r.parkedSamples() == 3 && r.entryAverage().toPlainString().equals("100.00"), "parking confirmations, not entry cohort");
        check(r.exitedSamples() == 2 && r.exitAverage().toPlainString().equals("120.00"), "only completed passage samples");
        check(report(run, "A").capacity() == 2 && report(run, "A").averageOccupancy().toPlainString().equals("50.0000"), "zone report");
    }
    private static void wrongBay() throws Exception {
        long run = run(AIRPORT); long id = session(run, "B1", "T1", BASE - 100, BASE + 1800, BASE + 5400, BASE + 5520, "EXITED");
        sql("""
                INSERT INTO parking_simulation.sim_violation(run_id,arrival_number,violation_type,detected_at,resolved_at,observed_plate,assigned_spot_id,observed_spot_id,penalty_amount,currency)
                SELECT run_id,arrival_number,'UNAUTHORIZED_PARKING',?,? ,plate,spot_id,'A1',100,'CNY' FROM parking_simulation.sim_session WHERE session_id=?
                """, BASE, BASE + 1800, id);
        check(report(run, "A").occupiedSeconds() == 1800, "wrong parking attributed to physical zone A");
        check(report(run, "B").occupiedSeconds() == 3600, "normal stay in assigned zone B starts after relocation");
        check(report(run, "").occupiedSeconds() == 5400, "relocation intervals sum without a gap or duplicate");
    }
    private static void scope() throws Exception {
        long run = run(AIRPORT), foreign = run("OTHER-AIRPORT");
        session(run, "A1", "T1", BASE, BASE + 100, null, null, "PARKED");
        session(foreign, "A1", "T1", BASE, BASE + 100, null, null, "PARKED");
        check(report(run, "").visits() == 1, "exact run filter");
        check(service.options().runs().stream().noneMatch(r -> r.id() == foreign), "airport-scoped selector");
        boolean denied = false; try { report(foreign, ""); } catch (SQLException expected) { denied = true; } check(denied, "foreign airport run rejected");
        try (var c = repository.openConnection(); var q = c.createStatement()) { q.execute("CREATE DATABASE IF NOT EXISTS statistics_other_layout"); }
        var other = new StatisticsService(() -> { var c = repository.openConnection(); c.setCatalog("statistics_other_layout"); return c; }, AIRPORT);
        denied = false; try { other.report(new Request(run, DAY, DAY, "", OccupancyPeriod.DAY, VisitPeriod.DAY)); } catch (SQLException expected) { denied = true; }
        check(denied, "foreign database run rejected before source projections");
        denied = false; try { report(run, "UNKNOWN"); } catch (IllegalArgumentException expected) { denied = true; } check(denied, "invalid zone rejected");
    }
    private static void baseline() throws Exception {
        long run = run(AIRPORT);
        sql("DELETE FROM parking_simulation.sim_spot_baseline WHERE run_id=? AND spot_id='B1'", run);
        check(report(run, "").capacity() == 2, "historical baseline capacity used instead of current bay count");
        sql("DELETE FROM parking_simulation.sim_spot_baseline WHERE run_id=?", run);
        Report legacy = report(run, "");
        check(legacy.capacity() == 3 && legacy.notes().stream().anyMatch(n -> n.contains("no bay baseline")), "legacy fallback explicitly disclosed");
        sql("INSERT INTO parking_simulation.sim_spot_baseline(run_id,spot_id,status) VALUES (?,'MISSING','AVAILABLE')", run);
        check(report(run, "").capacity() == 0 && report(run, "").notes().stream().anyMatch(n -> n.contains("missing from")), "missing historical bays do not invent capacity");
    }
    private static void readOnly() throws Exception {
        long run = run(AIRPORT); session(run, "A1", "T1", BASE, BASE + 100, BASE + 500, BASE + 620, "EXITED");
        String before = fingerprint();
        Report r = report(run, "");
        Report reopened = new StatisticsService(repository::openConnection, AIRPORT).report(r.request());
        service.options();
        check(r.equals(reopened), "reopened service sees same persisted report");
        check(before.equals(fingerprint()), "report queries do not change original source rows or statuses");
    }
    private static String fingerprint() throws Exception {
        try (var c = repository.openConnection(); var q = c.createStatement(); var r = q.executeQuery("""
                SELECT (SELECT COUNT(*) FROM parking_simulation.sim_session),
                       (SELECT COALESCE(SUM(CRC32(CONCAT(session_id,state,COALESCE(exited_at,0)))),0) FROM parking_simulation.sim_session),
                       (SELECT COALESCE(SUM(CRC32(CONCAT(spot_id,status))),0) FROM mia_parking_spot)
                """)) { r.next(); return r.getString(1) + "|" + r.getString(2) + "|" + r.getString(3); }
    }
    private static void sql(String text, Object... values) throws Exception {
        try (var c = repository.openConnection(); var q = c.prepareStatement(text)) {
            for (int n = 0; n < values.length; n++) q.setObject(n + 1, values[n]); q.executeUpdate();
        }
    }
}
