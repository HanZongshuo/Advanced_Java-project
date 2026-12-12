/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance;

import static org.example.maintenance.Maintenance.*;
import static org.example.maintenance.DeviceGateway.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import org.example.settlement.SettlementService.Connections;

/** Maintenance commands share the airport clock lock; occupied vehicle state is preserved. */
public class MaintenanceService {
    private final Connections connections;
    private final String airport;
    private final DeviceGateway gateway;
    public MaintenanceService(Connections connections, String airport, DeviceGateway gateway) {
        this.connections = Objects.requireNonNull(connections); this.airport = identifier(airport, 191); this.gateway = Objects.requireNonNull(gateway);
    }
    protected final MaintenanceService usingGateway(DeviceGateway replacement) { return new MaintenanceService(connections,airport,replacement); }
    private record Clock(long run, long at) { }
    private static final String COLUMNS = "r.run_id,r.virtual_at,p.spot_id,l.zone_id,p.status,COALESCE(m.camera_ok,TRUE),COALESCE(m.sensor_ok,TRUE),COALESCE(m.manual_closed,FALSE),COALESCE(m.repair_hold,FALSE),COALESCE(m.revision,0),COALESCE(m.message,'Devices healthy')";
    private static final String SOURCE = """
            FROM mia_parking_spot p JOIN mia_parking_lane l ON l.lane_id=p.lane_id
            JOIN parking_simulation.sim_run r ON r.run_id=? AND r.layout_database=DATABASE() AND r.airport_id=?
            LEFT JOIN parking_simulation.maintenance_bay m ON m.run_id=r.run_id AND m.spot_id=p.spot_id
            """;
    public Page page(String search, String zone, String state, int page, int size) throws SQLException {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid maintenance page");
        String term = search == null ? "" : search.strip().toUpperCase(Locale.ROOT), area = zone == null ? "" : zone.strip();
        if (!Set.of("ALL", "CLOSED", "FAULT", "OPEN", "READY").contains(state)) throw new IllegalArgumentException("Invalid access filter");
        try (var c = connections.open()) {
            c.setReadOnly(true); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            Clock clock = clock(c, false); var all = new ArrayList<Bay>();
            String order = state.equals("CLOSED") ? "COALESCE((SELECT MAX(o.sequence_no) FROM parking_simulation.maintenance_operation o WHERE o.run_id=r.run_id AND o.spot_id=p.spot_id),0) DESC,p.spot_id" : "p.spot_id";
            try (var q = c.prepareStatement("SELECT " + COLUMNS + SOURCE + " ORDER BY " + order)) {
                q.setLong(1, clock.run()); q.setString(2, airport);
                try (var r = q.executeQuery()) { while (r.next()) all.add(bay(r)); }
            }
            long restricted = all.stream().filter(Bay::closed).count(), faulty = all.stream().filter(b -> !b.cameraOk() || !b.sensorOk()).count();
            List<Bay> match = all.stream().filter(b -> b.spot().toUpperCase(Locale.ROOT).contains(term) && (area.isEmpty() || b.zone().equals(area)))
                    .filter(b -> switch (state) { case "CLOSED" -> b.closed(); case "FAULT" -> !b.cameraOk() || !b.sensorOk(); case "OPEN" -> !b.closed(); case "READY" -> b.repairHold() && b.cameraOk() && b.sensorOk() && !b.manualClosed(); default -> true; }).toList();
            int start = (int)Math.min(match.size(), (long)page * size), end = Math.min(match.size(), start + size);
            List<Fault> upcoming = upcoming(c, clock.run()); c.commit();
            return new Page(List.copyOf(match.subList(start, end)), match.size(), restricted, faulty, upcoming);
        }
    }
    public List<History> history(String spot) throws SQLException {
        try (var c = connections.open()) {
            c.setReadOnly(true); Clock clock = clock(c, false); var rows = new ArrayList<History>();
            try (var q = c.prepareStatement("SELECT operation_id,virtual_at,operation_kind,component,result,message,session_id,target_spot FROM parking_simulation.maintenance_operation WHERE run_id=? AND spot_id=? ORDER BY virtual_at DESC,sequence_no DESC LIMIT 100")) {
                q.setLong(1, clock.run()); q.setString(2, identifier(spot, 191));
                try (var r = q.executeQuery()) { while (r.next()) rows.add(new History(r.getString(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getObject(7, Long.class), r.getString(8))); }
            }
            return List.copyOf(rows);
        }
    }
    public Result fault(String key, String spot, Component component, String reason) throws SQLException {
        Objects.requireNonNull(component); String why = reason(reason);
        return execute(key, spot, "FAULT", component, why, -1, "", (c, clock, b) -> save(c,
                changed(b, component == Component.CAMERA ? false : b.cameraOk(), component == Component.SENSOR ? false : b.sensorOk(), b.manualClosed(), true, why),
                "RECORDED", "Fault reported: " + component + ". Bay closed to new allocations. " + why), null);
    }
    public Result close(String key, String spot, long revision, String reason) throws SQLException {
        String why = reason(reason);
        return execute(key, spot, "CLOSE", null, why, revision, "", (c, clock, b) ->
                save(c, changed(b, b.cameraOk(), b.sensorOk(), true, b.repairHold(), why), "UPDATED", "Bay closed for maintenance. " + why), null);
    }
    public Result test(String key, String spot, long revision, Component component, boolean repair) throws SQLException {
        Objects.requireNonNull(component);
        return execute(key, spot, repair ? "REPAIR_TEST" : "SELF_TEST", component, "", revision, "", (c, clock, b) -> {
            Response response = gateway.selfTest(new Request(key, spot, component));
            if (response == null || response.diagnostic() == null) throw new SQLException("Invalid device response");
            boolean ok = response.healthy();
            boolean camera = component == Component.CAMERA && (repair || !ok) ? ok : b.cameraOk();
            boolean sensor = component == Component.SENSOR && (repair || !ok) ? ok : b.sensorOk();
            return save(c, changed(b, camera, sensor, b.manualClosed(), b.repairHold() || repair || !ok, response.diagnostic()),
                    ok ? "TEST_PASSED" : "TEST_FAILED", response.diagnostic() + (ok ? ". Reopen explicitly after both devices are healthy." : ". Bay remains closed."));
        }, null);
    }
    public Result reopen(String key, String spot, long revision) throws SQLException {
        return execute(key, spot, "REOPEN", null, "", revision, "", (c, clock, b) -> {
            if (!b.cameraOk() || !b.sensorOk()) return new Change(b, "DENIED", "Repair both devices and pass self-tests before reopening");
            if (b.physical().equals("UNAVAILABLE") && activeVehicle(c, clock.run(), spot))
                return new Change(b, "DENIED", "A vehicle still uses this unavailable bay; reconcile it before reopening");
            if (b.physical().equals("UNAVAILABLE")) {
                try (var q = c.prepareStatement("UPDATE mia_parking_spot SET status='AVAILABLE' WHERE spot_id=? AND status='UNAVAILABLE'")) {
                    q.setString(1, spot); if (q.executeUpdate() != 1) throw new SQLException("Bay status changed");
                }
            }
            Bay next = new Bay(b.run(), b.at(), b.spot(), b.zone(), b.physical().equals("UNAVAILABLE") ? "AVAILABLE" : b.physical(),
                    true, true, false, false, b.revision() + 1, "Bay reopened");
            return save(c, next, "UPDATED", "Bay reopened. Existing vehicle state is preserved.");
        }, null);
    }
    public Result schedule(String key, String spot, Component component, long seconds, String reason) throws SQLException {
        Objects.requireNonNull(component); String why = reason(reason);
        if (seconds < 1 || seconds > 86400) throw new IllegalArgumentException("Schedule 1–86400 virtual seconds ahead");
        return execute(key, spot, "SCHEDULE_FAULT", component, why, -1, Long.toString(seconds),
                (c, clock, b) -> new Change(b, "SCHEDULED", "Fault scheduled for " + java.time.Instant.ofEpochSecond(Math.addExact(clock.at(), seconds)) + " (virtual UTC)"), seconds);
    }
    public Result cancel(String key, long eventId) throws SQLException {
        String spot;
        try (var c = connections.open()) {
            Clock clock = clock(c, false);
            try (var q = c.prepareStatement("SELECT spot_id FROM parking_simulation.maintenance_fault_event WHERE event_id=? AND run_id=?")) {
                q.setLong(1, eventId); q.setLong(2, clock.run());
                try (var r = q.executeQuery()) { if (!r.next()) throw new SQLException("Unknown scheduled fault in this airport/run"); spot = r.getString(1); }
            }
        }
        return execute(key, spot, "CANCEL_FAULT", null, "", -1, Long.toString(eventId), (c, clock, b) -> {
            try (var q = c.prepareStatement("UPDATE parking_simulation.maintenance_fault_event SET cancelled=TRUE WHERE event_id=? AND run_id=? AND NOT processed AND NOT cancelled")) {
                q.setLong(1, eventId); q.setLong(2, clock.run());
                return new Change(b, q.executeUpdate() == 1 ? "CANCELLED" : "DENIED", "Scheduled fault cancellation checked");
            }
        }, null);
    }
    private record Change(Bay bay, String status, String message) { }
    @FunctionalInterface private interface Action { Change run(Connection c, Clock clock, Bay bay) throws SQLException; }
    private Result execute(String key, String spot, String kind, Component component, String reason, long revision, String extra, Action action, Long delay) throws SQLException {
        identifier(key, 80); identifier(spot, 191);
        try (var c = connections.open()) {
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED); c.setAutoCommit(false);
            try {
                Clock clock = clock(c, true);
                String hash = digest(c.getCatalog() + "|" + airport + "|" + spot + "|" + kind + "|" + component + "|" + reason + "|" + revision + "|" + extra);
                try (var q = c.prepareStatement("SELECT payload_hash,run_id,virtual_at,spot_id,result,message FROM parking_simulation.maintenance_operation WHERE operation_id=?")) {
                    q.setString(1, key);
                    try (var r = q.executeQuery()) {
                        if (r.next()) {
                            if (!hash.equals(r.getString(1)) && !(Set.of("SELF_TEST","REPAIR_TEST").contains(kind)
                                    && org.example.persistence.LegacyDemoFingerprints.deviceTest(c.getCatalog()+"|"+airport+"|"+spot+"|"+kind+"|"+component+"|"+reason+"|"+revision+"|",r.getString(1))))
                                throw new SQLException("Maintenance operation ID reused for a different request");
                            Result result = new Result(key, r.getString(5), r.getLong(2), r.getLong(3), r.getString(4), r.getString(6)); c.commit(); return result;
                        }
                    }
                }
                Bay bay = load(c, clock, spot);
                Change change = revision >= 0 && revision != bay.revision() ? new Change(bay, "DENIED", "Bay changed; refresh before acting") : action.run(c, clock, bay);
                audit(c, key, hash, change.bay(), kind, component == null ? null : component.name(), change.status(), change.message(), null, null);
                if (delay != null && change.status().equals("SCHEDULED")) {
                    try (var q = c.prepareStatement("INSERT INTO parking_simulation.maintenance_fault_event(operation_id,run_id,executes_at,spot_id,component,reason) VALUES (?,?,?,?,?,?)")) {
                        q.setString(1, key); q.setLong(2, clock.run()); q.setLong(3, Math.addExact(clock.at(), delay));
                        q.setString(4, spot); q.setString(5, component.name()); q.setString(6, reason); q.executeUpdate();
                    }
                }
                c.commit(); return new Result(key, change.status(), clock.run(), clock.at(), spot, change.message());
            } catch (SQLException | RuntimeException error) { try { c.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); } throw error; }
        }
    }
    private Clock clock(Connection c, boolean lock) throws SQLException {
        try (var q = c.prepareStatement("SELECT run_id,virtual_at FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=? ORDER BY run_id DESC LIMIT 1" + (lock ? " FOR UPDATE" : ""))) {
            q.setString(1, airport); try (var r = q.executeQuery()) { if (!r.next()) throw new SQLException("Start the airport simulation before using maintenance"); return new Clock(r.getLong(1), r.getLong(2)); }
        }
    }
    private static Bay load(Connection c, Clock clock, String spot) throws SQLException {
        try (var q = c.prepareStatement("SELECT airport_id FROM parking_simulation.sim_run WHERE run_id=? AND layout_database=DATABASE()")) {
            q.setLong(1, clock.run());
            try (var r = q.executeQuery()) {
                if (!r.next()) throw new SQLException("Maintenance scope mismatch"); String airport = r.getString(1);
                try (var query = c.prepareStatement("SELECT " + COLUMNS + SOURCE + " WHERE p.spot_id=?")) {
                    query.setLong(1, clock.run()); query.setString(2, airport); query.setString(3, spot);
                    try (var rows = query.executeQuery()) {
                        if (!rows.next()) throw new SQLException("Unknown bay in this airport layout");
                        Bay b = bay(rows);
                        return new Bay(b.run(), clock.at(), b.spot(), b.zone(), b.physical(), b.cameraOk(), b.sensorOk(), b.manualClosed(), b.repairHold(), b.revision(), b.message());
                    }
                }
            }
        }
    }
    private static Bay bay(ResultSet r) throws SQLException {
        return new Bay(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5), r.getBoolean(6), r.getBoolean(7), r.getBoolean(8), r.getBoolean(9), r.getLong(10), r.getString(11));
    }
    private static Bay changed(Bay b, boolean camera, boolean sensor, boolean manual, boolean hold, String message) {
        return new Bay(b.run(), b.at(), b.spot(), b.zone(), b.physical(), camera, sensor, manual, hold, b.revision() + 1, message);
    }
    private static Change save(Connection c, Bay b, String status, String message) throws SQLException {
        if (b.restricted() && b.physical().equals("AVAILABLE")) {
            try (var q = c.prepareStatement("UPDATE mia_parking_spot SET status='UNAVAILABLE' WHERE spot_id=? AND status='AVAILABLE'")) {
                q.setString(1, b.spot()); if (q.executeUpdate() != 1) throw new SQLException("Bay changed during maintenance");
            }
            b = new Bay(b.run(), b.at(), b.spot(), b.zone(), "UNAVAILABLE", b.cameraOk(), b.sensorOk(), b.manualClosed(), b.repairHold(), b.revision(), b.message());
        }
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.maintenance_bay(run_id,spot_id,camera_ok,sensor_ok,manual_closed,repair_hold,revision,updated_at,message)
                VALUES (?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE camera_ok=VALUES(camera_ok),sensor_ok=VALUES(sensor_ok),manual_closed=VALUES(manual_closed),
                repair_hold=VALUES(repair_hold),revision=VALUES(revision),updated_at=VALUES(updated_at),message=VALUES(message)
                """)) {
            q.setLong(1, b.run()); q.setString(2, b.spot()); q.setBoolean(3, b.cameraOk()); q.setBoolean(4, b.sensorOk());
            q.setBoolean(5, b.manualClosed()); q.setBoolean(6, b.repairHold()); q.setLong(7, b.revision()); q.setLong(8, b.at()); q.setString(9, b.message()); q.executeUpdate();
        }
        return new Change(b, status, message);
    }
    private static boolean activeVehicle(Connection c, long run, String spot) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT 1 FROM parking_simulation.sim_session s WHERE s.run_id=? AND
                ((s.spot_id=? AND s.state IN ('PENDING','PARKED')) OR EXISTS
                (SELECT 1 FROM parking_simulation.sim_violation v WHERE v.run_id=s.run_id AND v.arrival_number=s.arrival_number
                 AND v.violation_type='UNAUTHORIZED_PARKING' AND v.resolved_at IS NULL AND v.observed_spot_id=?)) LIMIT 1
                """)) { q.setLong(1, run); q.setString(2, spot); q.setString(3, spot); try (var r = q.executeQuery()) { return r.next(); } }
    }
    private static void audit(Connection c, String key, String hash, Bay b, String kind, String component, String status, String message, Long session, String target) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.maintenance_operation(operation_id,payload_hash,run_id,spot_id,component,operation_kind,result,virtual_at,message,
                camera_ok,sensor_ok,manual_closed,repair_hold,revision,physical_status,session_id,target_spot) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """)) {
            q.setString(1, key); q.setString(2, hash); q.setLong(3, b.run()); q.setString(4, b.spot()); q.setString(5, component); q.setString(6, kind);
            q.setString(7, status); q.setLong(8, b.at()); q.setString(9, message); q.setBoolean(10, b.cameraOk()); q.setBoolean(11, b.sensorOk());
            q.setBoolean(12, b.manualClosed()); q.setBoolean(13, b.repairHold()); q.setLong(14, b.revision()); q.setString(15, b.physical());
            q.setObject(16, session); q.setString(17, target); q.executeUpdate();
        }
    }
    public static boolean restricted(Connection c, long run, String spot) throws SQLException {
        try (var q = c.prepareStatement("SELECT 1 FROM parking_simulation.maintenance_bay WHERE run_id=? AND spot_id=? AND (NOT camera_ok OR NOT sensor_ok OR manual_closed OR repair_hold)")) {
            q.setLong(1, run); q.setString(2, spot); try (var r = q.executeQuery()) { return r.next(); }
        }
    }
    public static List<Fault> upcoming(Connection c, long run) throws SQLException {
        var rows = new ArrayList<Fault>();
        try (var q = c.prepareStatement("SELECT event_id,executes_at,spot_id,component,reason FROM parking_simulation.maintenance_fault_event WHERE run_id=? AND NOT processed AND NOT cancelled ORDER BY executes_at,event_id LIMIT 100")) {
            q.setLong(1, run); try (var r = q.executeQuery()) { while (r.next()) rows.add(new Fault(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5))); }
        }
        return List.copyOf(rows);
    }
    /** Event simulator calls this on the airport transaction, before acknowledging the device event. */
    public static void processFault(Connection c, long run, Fault event) throws SQLException {
        Bay b = load(c, new Clock(run, event.at()), event.spot()); Component component = Component.valueOf(event.component());
        Change change = save(c, changed(b, component == Component.CAMERA ? false : b.cameraOk(), component == Component.SENSOR ? false : b.sensorOk(), b.manualClosed(), true, event.reason()),
                "RECORDED", "Scheduled " + component + " fault. " + event.reason());
        audit(c, "DEVICE-EVENT-" + event.id(), digest("DEVICE-EVENT|" + event.id()), change.bay(), "FAULT", component.name(), change.status(), change.message(), null, null);
        try (var q = c.prepareStatement("UPDATE parking_simulation.maintenance_fault_event SET processed=TRUE WHERE event_id=? AND run_id=? AND NOT processed AND NOT cancelled")) {
            q.setLong(1, event.id()); q.setLong(2, run); if (q.executeUpdate() != 1) throw new SQLException("Device event changed");
        }
    }
    public static void recordReroute(Connection c, long run, long at, String oldSpot, Long session, String newSpot) throws SQLException {
        Bay b = load(c, new Clock(run, at), oldSpot);
        audit(c, UUID.randomUUID().toString(), digest("REROUTE|" + session + "|" + at), b, "REROUTE", null,
                newSpot == null ? "WAITING" : "REROUTED", newSpot == null ? "Waiting for an eligible replacement bay" : "Vehicle redirected to " + newSpot, session, newSpot);
    }
    public static void prepareRun(Connection c, long run, Long previous, long at) throws SQLException {
        if (previous == null) return;
        try (var q = c.prepareStatement("""
                INSERT IGNORE INTO parking_simulation.maintenance_bay(run_id,spot_id,camera_ok,sensor_ok,manual_closed,repair_hold,revision,updated_at,message)
                SELECT ?,m.spot_id,m.camera_ok,m.sensor_ok,m.manual_closed,m.repair_hold,0,?,'Restriction carried from previous run'
                FROM parking_simulation.maintenance_bay m JOIN mia_parking_spot p ON p.spot_id=m.spot_id
                WHERE m.run_id=? AND (NOT m.camera_ok OR NOT m.sensor_ok OR m.manual_closed OR m.repair_hold)
                """)) { q.setLong(1, run); q.setLong(2, at); q.setLong(3, previous); q.executeUpdate(); }
        var ids = new ArrayList<String>();
        try (var q = c.prepareStatement("SELECT spot_id FROM parking_simulation.maintenance_bay WHERE run_id=?")) {
            q.setLong(1, run); try (var r = q.executeQuery()) { while (r.next()) ids.add(r.getString(1)); }
        }
        for (String spot : ids) { Bay b = load(c, new Clock(run, at), spot); Change change = save(c, b, "RECORDED", b.message()); audit(c, UUID.randomUUID().toString(), digest("BASELINE|" + run + "|" + spot), change.bay(), "RUN_BASELINE", null, change.status(), change.message(), null, null); }
    }
    /** Applies historical closure decisions without erasing parked/assigned vehicles. */
    public static void project(Connection c, long run, long at, Map<String, org.example.model.ParkingSpot.SpotStatus> states) throws SQLException {
        if (!MaintenanceSchema.exists(c)) return;
        try (var q = c.prepareStatement("""
                SELECT spot_id,camera_ok,sensor_ok,manual_closed,repair_hold,physical_status FROM
                (SELECT o.*,ROW_NUMBER() OVER(PARTITION BY spot_id ORDER BY virtual_at DESC,sequence_no DESC) AS n
                 FROM parking_simulation.maintenance_operation o WHERE run_id=? AND virtual_at<=?) x WHERE n=1
                """)) {
            q.setLong(1, run); q.setLong(2, at);
            try (var r = q.executeQuery()) {
                while (r.next()) {
                    String spot = r.getString(1); var state = states.get(spot);
                    if (state == null || (state != org.example.model.ParkingSpot.SpotStatus.AVAILABLE && state != org.example.model.ParkingSpot.SpotStatus.UNAVAILABLE && state != org.example.model.ParkingSpot.SpotStatus.BOOKED)) continue;
                    if (!r.getBoolean(2) || !r.getBoolean(3) || r.getBoolean(4) || r.getBoolean(5)) states.put(spot, org.example.model.ParkingSpot.SpotStatus.UNAVAILABLE);
                    else if (r.getString(6).equals("AVAILABLE") && state == org.example.model.ParkingSpot.SpotStatus.UNAVAILABLE) states.put(spot, org.example.model.ParkingSpot.SpotStatus.AVAILABLE);
                }
            }
        }
    }
    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static String identifier(String text, int max) { if (text == null || text.isBlank() || text.length() > max || !text.equals(text.strip())) throw new IllegalArgumentException("Invalid identifier"); return text; }
    private static String reason(String value) { value = value == null ? "" : value.strip(); if (value.isEmpty()) value = "Local maintenance demonstration"; if (value.length() > 160) throw new IllegalArgumentException("Use a reason of at most 160 characters"); return value; }
}
