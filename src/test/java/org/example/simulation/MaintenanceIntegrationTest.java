/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import org.example.simulation.demo.DemoMaintenanceService;

import org.example.simulation.demo.DeviceOutcome;

import static org.example.maintenance.DeviceGateway.*;
import static org.example.maintenance.Maintenance.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.example.integration.MiaIntegrationFixture;
import org.example.maintenance.*;
import org.example.integration.SettlementTestData;

/** Exercises maintenance against the actual allocator, durable events and MySQL rollback. */
public final class MaintenanceIntegrationTest {
    private static MiaIntegrationFixture.Prepared prepared;
    private static DemoMaintenanceService service;
    private static int scenarios, checks;
    private static long counter = 2_000_000;
    private record Fixture(long id, String spot, long arrival) { }
    public static void main(String[] args) throws Exception {
        String url = System.getenv("SETTLEMENT_TEST_URL"), directory = System.getenv("SETTLEMENT_TEST_DATADIR");
        if (directory == null || !java.nio.file.Path.of(directory).endsWith(java.nio.file.Path.of("target", "integration-it", "data")))
            throw new IllegalStateException("An isolated integration-it server is required");
        prepared = MiaIntegrationFixture.prepare(url, directory);
        try (var playback = prepared.repository().openPlayback(prepared.airport(), true)) { }
        prepared = MiaIntegrationFixture.prepare(url, directory);
        service = new DemoMaintenanceService(prepared.repository()::openConnection, "MIA", new org.example.simulation.demo.SimulatedDeviceGateway());
        test("free bay fault, self-tests, explicit reopening and idempotent report replay", MaintenanceIntegrationTest::faultAndRepair);
        test("two failed components and manual maintenance are cleared independently", MaintenanceIntegrationTest::bothDevices);
        test("arrival reservation is redirected away from a failed reserved bay", MaintenanceIntegrationTest::reservation);
        test("occupied bay retains timer, issues original invoice and stays closed after departure", MaintenanceIntegrationTest::occupied);
        test("pending driver is reallocated and delayed without premature billing", MaintenanceIntegrationTest::pending);
        test("no eligible replacement waits safely and later reroutes without a false timeout", MaintenanceIntegrationTest::noReplacement);
        test("durable scheduled fault fires at its virtual deadline and can be cancelled", MaintenanceIntegrationTest::scheduled);
        test("audit insertion failure rolls back availability, health and version", MaintenanceIntegrationTest::rollback);
        test("recreated service and historical replay preserve fault/repair decisions", MaintenanceIntegrationTest::replay);
        test("stale reopen racing a hardware fault cannot reopen the failed bay", MaintenanceIntegrationTest::concurrent);
        test("airport/database scope and schema transaction guard", MaintenanceIntegrationTest::scope);
        test("new run carries unresolved device restrictions until explicitly repaired", MaintenanceIntegrationTest::newRun);
        test("old self-test receipts replay through the outcome-free device API", MaintenanceIntegrationTest::legacySelfTest);
        System.out.println("PASS device maintenance: " + scenarios + " scenarios / " + checks + " assertions");
    }
    @FunctionalInterface private interface Test { void run() throws Exception; }
    private static void test(String name, Test work) throws Exception { work.run(); scenarios++; System.out.println("PASS " + name); }
    private static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    private static String key() { return UUID.randomUUID().toString(); }
    private static Connection connect() throws SQLException { return prepared.repository().openConnection(); }
    private static long run() throws Exception { try (var c = connect()) { return SettlementTestData.run(c); } }
    private static long now() throws Exception { try (var c = connect()) { return SettlementTestData.now(c); } }
    private static Bay bay(String spot) throws Exception { return service.page(spot, "", "ALL", 0, 100).bays().stream().filter(b -> b.spot().equals(spot)).findFirst().orElseThrow(); }
    private static String physical(String spot) throws Exception { return text("SELECT status FROM mia_parking_spot WHERE spot_id=?", spot); }
    private static String state(long id) throws Exception { return text("SELECT state FROM parking_simulation.sim_session WHERE session_id=?", id); }
    private static void advance(long seconds) throws Exception { try (var p = prepared.repository().openPlayback(prepared.airport())) { p.advance(seconds); } }
    private static String free() throws Exception {
        try (var c = connect(); var q = c.prepareStatement("""
                SELECT p.spot_id FROM mia_parking_spot p JOIN mia_spot_distance d ON d.spot_id=p.spot_id AND d.terminal_id='T1'
                WHERE p.status='AVAILABLE' AND p.spot_type='GENERAL' AND p.vehicle_type='CAR' AND NOT p.is_accessible AND NOT p.charging_available
                  AND p.width_cm>=180 AND p.length_cm>=450 AND p.max_height_cm>=160
                  AND NOT EXISTS(SELECT 1 FROM parking_simulation.sim_reservation b WHERE b.run_id=? AND b.spot_id=p.spot_id AND b.state='HELD')
                ORDER BY p.spot_id DESC LIMIT 1
                """)) {
            q.setLong(1, run()); try (var r = q.executeQuery()) { if (!r.next()) throw new AssertionError("No free fixture bay"); return r.getString(1); }
        }
    }
    private static void repair(String spot, Component component) throws Exception { service.test(key(), spot, bay(spot).revision(), component, DeviceOutcome.PASS, true); }
    private static void clean(String spot) throws Exception {
        if (!bay(spot).cameraOk()) repair(spot, Component.CAMERA);
        if (!bay(spot).sensorOk()) repair(spot, Component.SENSOR);
        service.reopen(key(), spot, bay(spot).revision());
    }
    private static void faultAndRepair() throws Exception {
        String spot = free(), key = key(); long before = bay(spot).revision();
        Result fault = service.fault(key, spot, Component.CAMERA, "Camera disconnected");
        check(!bay(spot).cameraOk() && physical(spot).equals("UNAVAILABLE"), "fault closes free physical bay");
        check(service.fault(key, spot, Component.CAMERA, "Camera disconnected").equals(fault) && bay(spot).revision() == before + 1, "same report id recorded once");
        boolean mismatch = false; try { service.fault(key, spot, Component.SENSOR, "Changed"); } catch (SQLException expected) { mismatch = true; }
        check(mismatch, "changed payload with same id rejected");
        check(service.reopen(key(), spot, before).status().equals("DENIED"), "stale operator cannot open");
        check(service.reopen(key(), spot, bay(spot).revision()).status().equals("DENIED"), "failed camera blocks reopen");
        check(service.test(key(), spot, bay(spot).revision(), Component.CAMERA, DeviceOutcome.FAIL, true).status().equals("TEST_FAILED"), "failed repair check retained");
        service.test(key(), spot, bay(spot).revision(), Component.CAMERA, DeviceOutcome.PASS, false);
        check(!bay(spot).cameraOk(), "a standalone check does not clear the reported fault workflow");
        repair(spot, Component.CAMERA);
        check(bay(spot).cameraOk() && bay(spot).repairHold() && physical(spot).equals("UNAVAILABLE"), "successful repair still requires explicit open");
        clean(spot); check(!bay(spot).closed() && physical(spot).equals("AVAILABLE"), "explicit reopen releases free bay");
        service.fault(key, spot, Component.CAMERA, "Camera disconnected");
        check(!bay(spot).closed(), "late replay of an old message cannot refault a repaired bay");
        check(service.history(spot).stream().filter(h -> h.id().equals(key)).count() == 1, "one persistent original fault record");
    }
    private static void bothDevices() throws Exception {
        String spot = free();
        service.close(key(), spot, bay(spot).revision(), "Cleaning");
        service.fault(key(), spot, Component.CAMERA, "Camera"); service.fault(key(), spot, Component.SENSOR, "Sensor");
        repair(spot, Component.CAMERA); check(!bay(spot).sensorOk() && bay(spot).manualClosed(), "other device and manual closure retained");
        check(service.reopen(key(), spot, bay(spot).revision()).status().equals("DENIED"), "one repaired device is insufficient");
        repair(spot, Component.SENSOR); check(bay(spot).manualClosed() && bay(spot).repairHold(), "repair does not silently cancel manual maintenance");
        clean(spot); check(!bay(spot).closed(), "both devices ready and explicit release opens bay");
    }
    private static void reservation() throws Exception {
        String spot; long reservation, at;
        try (var c = connect(); var q = c.prepareStatement("SELECT reservation_id,spot_id,arrival_at FROM parking_simulation.sim_reservation WHERE run_id=? AND state='HELD' ORDER BY arrival_at LIMIT 1")) {
            q.setLong(1, run()); try (var r = q.executeQuery()) { r.next(); reservation = r.getLong(1); spot = r.getString(2); at = r.getLong(3); }
        }
        service.fault(key(), spot, Component.SENSOR, "Reserved bay sensor failed");
        var forecast = new GateForecast(prepared.airport());
        long arrival = -reservation;
        var preview = journey(forecast, arrival);
        check(preview.bay() != null && !preview.bay().equals(spot), "gate preview suggests a replacement for the failed bay");
        check(preview.walk() != null && preview.walk().distance()
                == prepared.airport().walkingDistanceMeters(preview.bay(), preview.terminal()).orElseThrow(),
                "preview walking distance starts at the replacement bay");
        advance(at - now() + 1);
        String replacement = text("SELECT spot_id FROM parking_simulation.sim_session WHERE run_id=? AND arrival_number=?", run(), arrival);
        check(!replacement.equals(spot), "booked driver receives an eligible replacement");
        check(physical(spot).equals("UNAVAILABLE"), "failed reserved bay remains closed");
        check(service.history(spot).stream().anyMatch(h -> h.kind().equals("REROUTE") && replacement.equals(h.target())), "reservation reroute audited");

        var driving = journey(forecast, arrival);
        check(driving.status() == GateForecast.Status.DRIVING && driving.bay().equals(replacement), "journey follows the actual bay after entry");
        check(driving.plate().equals(preview.plate()) && driving.userId().equals(preview.userId()), "journey retains the same plate and user");
        advance(driving.atBay() - now());
        var walking = journey(forecast, arrival);
        check(walking.status() == GateForecast.Status.WALKING && walking.bay().equals(replacement), "parked journey retains its bay as walking origin");
        check(walking.walk().at() > walking.atBay() && walking.flight().equals(preview.flight()), "terminal ETA and flight stay linked to the same journey");
        clean(spot);
    }
    private static GateForecast.Journey journey(GateForecast forecast, long arrival) throws SQLException {
        try (var c = connect()) {
            return forecast.read(c, 15).journeys().stream()
                    .filter(journey -> journey.number() == arrival).findFirst().orElseThrow();
        }
    }

    private static Fixture pendingFixture() throws Exception {
        String spot = free(); long run = run(), at = now(), arrival;
        try (var c = connect()) {
            ScenarioSettings settings = ScenarioStore.frozen(c, prepared.airport(), run);
            long seed = scalar("SELECT seed FROM parking_simulation.sim_run WHERE run_id=?", run);
            do { arrival = -(++counter); }
            while (settings.occurs(seed, arrival, 23, settings.wrongParking()) || settings.occurs(seed, arrival, 19, settings.overstay()) || settings.occurs(seed, arrival, 13, settings.exitDelay()));
            long flight = scalar("SELECT MIN(flight_id) FROM parking_simulation.sim_flight WHERE run_id=? AND terminal_id='T1'", run);
            long id;
            try (var q = c.prepareStatement("""
                    INSERT INTO parking_simulation.sim_session(run_id,arrival_number,arrived_at,user_id,identity_ref,identity_verified,user_category,
                    subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,electric,charging_required,accessible_required,expected_seconds,
                    flight_id,terminal_id,spot_id,state) VALUES (?,?,?,'DEVICE-TEST','TEST-ID',TRUE,'OCCASIONAL',FALSE,?,'CAR',180,450,160,FALSE,FALSE,FALSE,60,?,'T1',?,'PENDING')
                    """, Statement.RETURN_GENERATED_KEYS)) {
                q.setLong(1, run); q.setLong(2, arrival); q.setLong(3, at); q.setString(4, "M-" + UUID.randomUUID().toString().substring(0, 12));
                q.setLong(5, flight); q.setString(6, spot); q.executeUpdate(); try (var r = q.getGeneratedKeys()) { r.next(); id = r.getLong(1); }
            }
            sql("UPDATE mia_parking_spot SET status='PENDING' WHERE spot_id=? AND status='AVAILABLE'", spot);
            SimulationRunner.enqueue(c, run, at + 1, SimulationRunner.EventType.PARK, arrival);
            SimulationRunner.enqueue(c, run, at + 180, SimulationRunner.EventType.CHECK_ENTRY, arrival);
            return new Fixture(id, spot, arrival);
        }
    }
    private static void occupied() throws Exception {
        Fixture f = pendingFixture(); advance(1);
        long parked = scalar("SELECT parked_at FROM parking_simulation.sim_session WHERE session_id=?", f.id());
        service.fault(key(), f.spot(), Component.CAMERA, "Occupied bay camera fault");
        check(state(f.id()).equals("PARKED") && physical(f.spot()).equals("OCCUPIED"), "fault cannot erase parked vehicle");
        check(scalar("SELECT parked_at FROM parking_simulation.sim_session WHERE session_id=?", f.id()) == parked, "parking clock unchanged");
        advance(61);
        check(state(f.id()).equals("LEFT_SPOT") && physical(f.spot()).equals("UNAVAILABLE"), "departure frees vehicle but not faulty bay");
        check(scalar("SELECT billable_seconds FROM parking_simulation.sim_session WHERE session_id=?", f.id()) == 60, "original billing duration preserved");
        check(scalar("SELECT COUNT(*) FROM parking_simulation.billing_invoice WHERE session_id=?", f.id()) == 1, "one original invoice");
        clean(f.spot());
    }
    private static void pending() throws Exception {
        Fixture f = pendingFixture(); long beforeReroute = now();
        service.fault(key(), f.spot(), Component.SENSOR, "Approaching bay sensor fault"); advance(1);
        String target = text("SELECT spot_id FROM parking_simulation.sim_session WHERE session_id=?", f.id());
        check(!target.equals(f.spot()) && state(f.id()).equals("PENDING"), "driver redirected before simulated parking");
        check(physical(f.spot()).equals("UNAVAILABLE") && physical(target).equals("PENDING"), "old bay closed; replacement reserved");
        var past = prepared.repository().readSimulationView("MIA", beforeReroute, run());
        check(past.assignments().containsKey(f.spot()) && past.assignments().get(f.spot()).status() == org.example.model.ParkingSpot.SpotStatus.PENDING,
                "historical view retains the original approaching assignment before reroute");
        check(scalar("SELECT COUNT(*) FROM parking_simulation.billing_invoice WHERE session_id=?", f.id()) == 0, "no invoice before actual parking and leaving");
        advance(30); check(state(f.id()).equals("PARKED"), "rerouted driver reaches replacement after grace period");
        check(service.history(f.spot()).stream().anyMatch(h -> h.session() != null && h.session() == f.id() && target.equals(h.target())), "session and target linked in audit");
        clean(f.spot());
    }
    private static void noReplacement() throws Exception {
        Fixture f = pendingFixture(); service.fault(key(), f.spot(), Component.CAMERA, "No replacement scenario");
        var temporarilyClosed = new ArrayList<String>();
        try (var c = connect(); var q = c.createStatement(); var r = q.executeQuery("SELECT spot_id FROM mia_parking_spot WHERE status='AVAILABLE'")) { while (r.next()) temporarilyClosed.add(r.getString(1)); }
        sql("UPDATE mia_parking_spot SET status='UNAVAILABLE' WHERE status='AVAILABLE'");
        try {
            advance(1);
            check(state(f.id()).equals("PENDING") && text("SELECT spot_id FROM parking_simulation.sim_session WHERE session_id=?", f.id()).equals(f.spot()), "unavailable replacements do not lose the assignment");
            check(service.history(f.spot()).stream().anyMatch(h -> h.status().equals("WAITING")), "waiting condition reported");
        } finally {
            try (var c = connect(); var q = c.prepareStatement(
                    "UPDATE mia_parking_spot SET status='AVAILABLE' WHERE spot_id=? AND status='UNAVAILABLE'")) {
                c.setAutoCommit(false);
                for (String spot : temporarilyClosed) { q.setString(1, spot); q.addBatch(); }
                q.executeBatch();
                c.commit();
            }
        }
        advance(61); check(state(f.id()).equals("PARKED"), "pending driver recovers when replacement capacity returns");
        check(scalar("SELECT COUNT(*) FROM parking_simulation.sim_violation WHERE run_id=? AND arrival_number=? AND violation_type='ENTRY_TIMEOUT'", run(), f.arrival()) == 0, "maintenance waiting does not generate a false travel fine");
        clean(f.spot());
    }
    private static void scheduled() throws Exception {
        String spot = free(); long due = now() + 3;
        String key = key(); service.schedule(key, spot, Component.SENSOR, 3, "Scheduled disconnect");
        check(!bay(spot).closed() && !service.page("", "", "ALL", 0, 1).upcoming().isEmpty(), "schedule is durable but not an early fault");
        advance(2); check(bay(spot).sensorOk(), "device remains healthy before deadline"); advance(1);
        check(!bay(spot).sensorOk() && bay(spot).closed(), "fault fires at virtual deadline");
        check(service.history(spot).stream().anyMatch(h -> h.kind().equals("FAULT") && h.at() == due), "fault audit timestamp is event time, not previous clock");
        clean(spot);
        service.schedule(key(), spot, Component.CAMERA, 3, "Cancelled disconnect");
        long event = service.page("", "", "ALL", 0, 1).upcoming().stream().filter(f -> f.spot().equals(spot) && f.component().equals("CAMERA")).findFirst().orElseThrow().id();
        check(service.cancel(key(), event).status().equals("CANCELLED"), "pending device event can be cancelled"); advance(3);
        check(bay(spot).cameraOk() && !bay(spot).closed(), "cancelled fault does not execute");
    }
    private static void rollback() throws Exception {
        String spot = free(), id = key(); long revision = bay(spot).revision();
        try (var c = connect(); var q = c.createStatement()) {
            q.execute("DROP TRIGGER IF EXISTS parking_simulation.maintenance_reject_audit");
            q.execute("CREATE TRIGGER parking_simulation.maintenance_reject_audit BEFORE INSERT ON parking_simulation.maintenance_operation FOR EACH ROW BEGIN IF NEW.operation_id='" + id + "' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Injected audit failure'; END IF; END");
        }
        boolean failed = false;
        try { service.fault(id, spot, Component.CAMERA, "Rollback"); } catch (SQLException expected) { failed = true; }
        finally { try (var c = connect(); var q = c.createStatement()) { q.execute("DROP TRIGGER parking_simulation.maintenance_reject_audit"); } }
        check(failed && physical(spot).equals("AVAILABLE") && bay(spot).cameraOk() && bay(spot).revision() == revision, "source and health rolled back together");
        service.fault(id, spot, Component.CAMERA, "Rollback");
        check(bay(spot).closed(), "same request can retry after rollback"); clean(spot);
    }
    private static void replay() throws Exception {
        String spot = free(); long at = now(), run = run(); service.fault(key(), spot, Component.CAMERA, "Replay");
        var recreated = new DemoMaintenanceService(prepared.repository()::openConnection, "MIA", new org.example.simulation.demo.SimulatedDeviceGateway());
        check(recreated.page(spot, "", "FAULT", 0, 10).total() == 1, "new service recovers persistent device state");
        advance(1); clean(spot);
        check(prepared.repository().readSimulationView("MIA", at, run).states().get(spot) == org.example.model.ParkingSpot.SpotStatus.UNAVAILABLE, "historical view remains closed before repair");
        check(prepared.repository().readSimulationView("MIA", now(), run).states().get(spot) == org.example.model.ParkingSpot.SpotStatus.AVAILABLE, "historical reopening is restored");
    }
    private static void concurrent() throws Exception {
        String spot = free(); long revision = bay(spot).revision();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var opening = workers.submit(() -> service.reopen(key(), spot, revision));
            var failure = workers.submit(() -> service.fault(key(), spot, Component.SENSOR, "Concurrent fault"));
            opening.get(30, TimeUnit.SECONDS); failure.get(30, TimeUnit.SECONDS);
        }
        check(!bay(spot).sensorOk() && bay(spot).closed() && physical(spot).equals("UNAVAILABLE"), "fault wins regardless of interleaving"); clean(spot);
    }
    private static void scope() throws Exception {
        String spot = free(); String before = physical(spot); boolean denied = false;
        try { new DemoMaintenanceService(prepared.repository()::openConnection, "FOREIGN", new org.example.simulation.demo.SimulatedDeviceGateway()).fault(key(), spot, Component.CAMERA, "Foreign"); }
        catch (SQLException expected) { denied = true; }
        check(denied && physical(spot).equals(before), "foreign airport cannot modify bay");
        try (var c = connect(); var q = c.createStatement()) { q.execute("CREATE DATABASE IF NOT EXISTS maintenance_other_layout"); }
        denied = false;
        try { new DemoMaintenanceService(() -> { var c = connect(); c.setCatalog("maintenance_other_layout"); return c; }, "MIA", new org.example.simulation.demo.SimulatedDeviceGateway()).fault(key(), spot, Component.CAMERA, "Foreign"); }
        catch (SQLException expected) { denied = true; } check(denied, "foreign database cannot target airport");
        try (var c = connect()) { c.setAutoCommit(false); denied = false; try { MaintenanceSchema.initialize(c); } catch (SQLException expected) { denied = true; } c.rollback(); }
        check(denied, "schema setup cannot commit active transactions");
        long count = scalar("SELECT COUNT(*) FROM parking_simulation.maintenance_operation"); service.page("", "", "ALL", 0, 50); service.history(spot);
        check(scalar("SELECT COUNT(*) FROM parking_simulation.maintenance_operation") == count, "read-only pages do not create audit records");
    }
    private static void newRun() throws Exception {
        String spot = free(); service.fault(key(), spot, Component.CAMERA, "Carry forward");
        long old = run(); try (var playback = prepared.repository().openPlayback(prepared.airport(), true)) { }
        check(run() != old && !bay(spot).cameraOk() && physical(spot).equals("UNAVAILABLE"), "new simulation does not silently repair a faulty device");
        check(service.history(spot).stream().anyMatch(h -> h.kind().equals("RUN_BASELINE")), "new run restriction baseline recorded");
        clean(spot); check(physical(spot).equals("AVAILABLE"), "new run still supports explicit recovery");
    }
    private static void legacySelfTest() throws Exception {
        String spot=free(),operation=key();long revision=bay(spot).revision();
        Result original=service.test(operation,spot,revision,Component.CAMERA,DeviceOutcome.PASS,false);
        try(var c=connect();var q=c.prepareStatement("UPDATE parking_simulation.maintenance_operation SET payload_hash=? WHERE operation_id=?")) {
            String canonical=c.getCatalog()+"|MIA|"+spot+"|SELF_TEST|CAMERA||"+revision+"|PASS";
            q.setString(1,java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            q.setString(2,operation);q.executeUpdate();
        }
        var core=new org.example.maintenance.MaintenanceService(prepared.repository()::openConnection,"MIA",request -> {
            throw new AssertionError("A replay must not run the physical device again");
        });
        check(core.test(operation,spot,revision,Component.CAMERA,false).equals(original),"legacy self-test record remains idempotent");
        boolean rejected=false;
        try { core.test(operation,spot,revision,Component.SENSOR,false); } catch(SQLException expected) { rejected=true; }
        check(rejected,"changed component is rejected even for a legacy receipt");
    }
    private static String text(String sql, Object... values) throws Exception {
        try (var c = connect(); var q = c.prepareStatement(sql)) { for (int n = 0; n < values.length; n++) q.setObject(n + 1, values[n]); try (var r = q.executeQuery()) { if (!r.next()) throw new AssertionError("Missing fixture row"); return r.getString(1); } }
    }
    private static long scalar(String sql, Object... values) throws Exception { return Long.parseLong(text(sql, values)); }
    private static void sql(String sql, Object... values) throws Exception {
        try (var c = connect(); var q = c.prepareStatement(sql)) { for (int n = 0; n < values.length; n++) q.setObject(n + 1, values[n]); q.executeUpdate(); }
    }
}
