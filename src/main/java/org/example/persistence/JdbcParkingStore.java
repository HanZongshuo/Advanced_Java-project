/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.persistence;

import java.sql.*;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.example.application.port.ParkingStore;
import org.example.application.ParkingEnforcementService.Check;
import org.example.application.ParkingLifecycleService.Session;
import org.example.application.SpotAllocator;
import org.example.device.EntryGate;
import org.example.model.AllocationRequest;
import org.example.model.AllocationRequest.Driver;
import org.example.model.AllocationRequest.FlightChoice;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.ParkingViolation;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;

public final class JdbcParkingStore implements ParkingStore {
    private final Connection connection;
    public JdbcParkingStore(Connection connection) { this.connection = Objects.requireNonNull(connection); }

    public boolean activeVehicle(long run, String plate) throws SQLException {
        try (var q=connection.prepareStatement("SELECT 1 FROM parking_simulation.sim_session WHERE run_id=? AND plate=? AND state IN ('PENDING','PARKED','LEFT_SPOT') LIMIT 1")) {
            q.setLong(1,run); q.setString(2,plate);
            try(var rows=q.executeQuery()) { return rows.next(); }
        }
    }
    public Map<String, SpotStatus> spotStates() throws SQLException {
        var states = new HashMap<String, SpotStatus>();
        try(var q=connection.createStatement(); var rows=q.executeQuery("SELECT spot_id,status FROM mia_parking_spot")) {
            while(rows.next()) states.put(rows.getString(1),SpotStatus.valueOf(rows.getString(2)));
        }
        return states;
    }
    public boolean accessible(long run, AllocationRequest request, long at) throws SQLException {
        return org.example.security.AccessibilityService.authorized(connection,run,request.driver().id(),request.driver().plate(),at);
    }
    public boolean restricted(long run, String spot) throws SQLException {
        return org.example.maintenance.MaintenanceSchema.enabled() && org.example.maintenance.MaintenanceService.restricted(connection,run,spot);
    }
    public void parked(long session, long at) throws SQLException {
        update("UPDATE parking_simulation.sim_session SET state='PARKED',parked_at=? WHERE session_id=? AND state='PENDING'",at,session);
    }
    public void left(long session, long at) throws SQLException {
        update("UPDATE parking_simulation.sim_session SET state='LEFT_SPOT',left_spot_at=?,billable_seconds=?-parked_at WHERE session_id=? AND state='PARKED' AND parked_at IS NOT NULL",at,at,session);
    }
    public void evaded(long session, long at, long seconds) throws SQLException {
        update("UPDATE parking_simulation.sim_session SET state='LEFT_SPOT',parked_at=?,left_spot_at=?,billable_seconds=? WHERE session_id=? AND state='PENDING'",at-seconds,at,seconds,session);
    }
    public void exited(long session, long at) throws SQLException {
        update("UPDATE parking_simulation.sim_session SET state='EXITED',exited_at=? WHERE session_id=? AND state='LEFT_SPOT'",at,session);
    }
    public void reassign(long session, String oldSpot, SpotAllocator.Recommendation replacement) throws SQLException {
        try(var q=connection.prepareStatement("UPDATE parking_simulation.sim_session SET spot_id=?,recommendation_score=? WHERE session_id=? AND state='PENDING' AND spot_id=?")) {
            q.setString(1,replacement.spotId()); q.setDouble(2,replacement.score()); q.setLong(3,session); q.setString(4,oldSpot);
            if(q.executeUpdate()!=1) throw new SQLException("Pending session changed during reroute");
        }
    }
    public void recordReroute(long run, long at, String oldSpot, long session, String replacement) throws SQLException {
        if (org.example.maintenance.MaintenanceSchema.enabled())
            org.example.maintenance.MaintenanceService.recordReroute(connection,run,at,oldSpot,session,replacement);
    }
    public void closeReservation(long run, long id, long at, boolean assigned) throws SQLException {
        try (var q = connection.prepareStatement("""
                UPDATE parking_simulation.sim_reservation SET state=?,closed_at=?
                WHERE run_id=? AND reservation_id=? AND state='HELD'
                """)) {
            q.setString(1, assigned ? "REDEEMED" : "REJECTED"); q.setLong(2, at); q.setLong(3, run); q.setLong(4, id);
            if (q.executeUpdate() != 1) throw new SQLException("Parking reservation has already been closed");
        }
    }
    private void update(String sql,long... values) throws SQLException {
        try(var q=connection.prepareStatement(sql)) {
            for(int i=0;i<values.length;i++) q.setLong(i+1,values[i]);
            if(q.executeUpdate()!=1) throw new SQLException("Unexpected parking session state; event remains pending");
        }
    }
    private static long utcSeconds(LocalDateTime time) { return time==null ? Long.MIN_VALUE : time.toEpochSecond(ZoneOffset.UTC); }

    public void recordEntry( long run, long number, long at,
            EntryGate.Reading reading, boolean admitted) throws SQLException {
        var input = reading.request();
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_entry_gate (session_id,gate_id,observed_plate,crossed_at,
                        departure_flight,arrival_flight,destination_terminal,airline_code,supplied_subscription)
                SELECT session_id,?,?,?,?,?,?,?,? FROM parking_simulation.sim_session WHERE run_id=? AND arrival_number=?
                """)) {
            insert.setString(1, reading.gateId());
            insert.setString(2, input.vehicle().licensePlate());
            insert.setObject(3, admitted ? at : null, Types.BIGINT);
            insert.setString(4, input.departureFlightNumber());
            insert.setString(5, input.arrivalFlightNumber());
            insert.setString(6, input.terminalId());
            insert.setString(7, input.airlineCode());
            insert.setString(8, input.subscriptionNumber());
            insert.setLong(9, run);
            insert.setLong(10, number);
            insert.executeUpdate();
        }
    }

    public void saveRequest( long runId, long number, long at,
            AllocationRequest request, SpotAllocator.Recommendation recommendation, String rejection)
            throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_session (run_id, arrival_number, arrived_at, user_id,
                    identity_ref, identity_verified, user_category, subscription_number, subscription_valid,
                    plate, vehicle_type, width_cm, length_cm, height_cm, electric, charging_required,
                    accessible_required, expected_seconds, flight_id, terminal_id, spot_id,
                    recommendation_score, state, rejection_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            var driver = request.driver();
            insert.setLong(1, runId);
            insert.setLong(2, number);
            insert.setLong(3, at);
            insert.setString(4, driver.id());
            insert.setString(5, driver.identityRef());
            insert.setBoolean(6, driver.identityActive());
            insert.setString(7, driver.category().name());
            insert.setString(8, driver.subscriptionNumber());
            insert.setBoolean(9, request.subscriptionValid());
            insert.setString(10, driver.plate());
            insert.setString(11, request.vehicleType().name());
            insert.setInt(12, request.size().widthCm());
            insert.setInt(13, request.size().lengthCm());
            insert.setInt(14, request.size().maxHeightCm());
            insert.setBoolean(15, request.electric());
            insert.setBoolean(16, request.charging());
            insert.setBoolean(17, request.accessible());
            insert.setLong(18, request.expectedSeconds());
            insert.setLong(19, request.flight().id());
            insert.setString(20, request.flight().terminalId());
            if (recommendation == null) {
                insert.setNull(21, Types.VARCHAR);
                insert.setNull(22, Types.DOUBLE);
            } else {
                insert.setString(21, recommendation.spotId());
                insert.setDouble(22, recommendation.score());
            }
            insert.setString(23, recommendation == null ? "REJECTED" : "PENDING");
            insert.setString(24, rejection);
            insert.executeUpdate();
        }
    }
    public Driver driver( long run, String plate) throws SQLException {
        try (var query = connection.prepareStatement("SELECT * FROM parking_simulation.sim_driver WHERE run_id=? AND license_plate=?")) {
            query.setLong(1, run);
            query.setString(2, plate);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return null;
                var from = rows.getObject("valid_from_utc", LocalDateTime.class);
                var until = rows.getObject("valid_until_utc", LocalDateTime.class);
                return new Driver(rows.getString("user_id"), rows.getString("identity_ref"),
                        UserType.valueOf(rows.getString("category")), rows.getBoolean("identity_active"),
                        rows.getString("license_plate"), VehicleType.valueOf(rows.getString("vehicle_type")),
                        rows.getString("subscription_number"), utcSeconds(from), utcSeconds(until),
                        rows.getBoolean("subscription_active"));
            }
        }
    }

    public FlightChoice destination( long runId, long at, String value,
            String direction) throws SQLException {
        String sql = direction == null ? """
                SELECT * FROM parking_simulation.sim_flight
                WHERE run_id=? AND airline_code=? AND scheduled_at>=?
                ORDER BY scheduled_at,flight_id LIMIT 1
                """ : """
                SELECT * FROM parking_simulation.sim_flight
                WHERE run_id=? AND flight_number=? AND direction=?
                ORDER BY ABS(scheduled_at-?),scheduled_at,flight_id LIMIT 1
                """;
        try (var query = connection.prepareStatement(sql)) {
            query.setLong(1, runId);
            query.setString(2, value.strip().toUpperCase(Locale.ROOT));
            if (direction != null) query.setString(3, direction);
            query.setLong(direction == null ? 3 : 4, at);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return null;
                return new FlightChoice(rows.getLong("flight_id"), rows.getString("terminal_id"),
                        direction != null && direction.equals("DEPARTURE"), rows.getLong("scheduled_at"),
                        direction == null ? null : rows.getString("flight_number"), rows.getString("airline_code"),
                        direction == null ? null : rows.getString("remote_airport_code"));
            }
        }
    }

    public Session session( long runId, long arrivalNumber) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT session_id, spot_id, expected_seconds, plate, state, terminal_id FROM parking_simulation.sim_session
                WHERE run_id = ? AND arrival_number = ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, arrivalNumber);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Missing parking session for arrival " + arrivalNumber);
                }
                return new Session(rows.getLong(1), rows.getString(2), rows.getLong(3), rows.getString(4), rows.getString(5), rows.getString(6));
            }
        }
    }

    public boolean changeSpot( String spotId, SpotStatus expected, SpotStatus next)
            throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE mia_parking_spot SET status = ? WHERE spot_id = ? AND status = ?
                """)) {
            update.setString(1, next.name());
            update.setString(2, spotId);
            update.setString(3, expected.name());
            return update.executeUpdate() == 1;
        }
    }

    public String airport( long run) throws SQLException {
        try (var query = connection.prepareStatement("SELECT airport_id FROM parking_simulation.sim_run WHERE run_id=? AND layout_database=DATABASE()")) {
            query.setLong(1, run);
            try (var rows = query.executeQuery()) { if (!rows.next()) throw new SQLException("Exit airport mismatch"); return rows.getString(1); }
        }
    }

    public void cancel( long runId, long number, Check type) throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_compliance_event SET processed = TRUE
                WHERE run_id = ? AND reference_number = ? AND event_type = ? AND NOT processed
                """)) {
            update.setLong(1, runId);
            update.setLong(2, number);
            update.setString(3, type.name());
            update.executeUpdate();
        }
    }

    public void recordViolation( long runId, long number, ParkingViolation type, long at,
            String plate, String assigned, String observed) throws SQLException {
        long id;
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_violation
                    (run_id, arrival_number, violation_type, detected_at, observed_plate, assigned_spot_id,
                     observed_spot_id, penalty_amount, currency)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            insert.setLong(1, runId);
            insert.setLong(2, number);
            insert.setString(3, type.name());
            insert.setLong(4, at);
            insert.setString(5, plate);
            insert.setString(6, assigned);
            insert.setString(7, observed);
            insert.setInt(8, type.penalty());
            insert.setString(9, ParkingViolation.CURRENCY);
            insert.executeUpdate();
            try (var keys = insert.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Missing parking violation ID");
                id = keys.getLong(1);
            }
        }
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_security_notice (violation_id, recipient, notified_at)
                VALUES (?, 'CONTROL_CENTER', ?), (?, 'MOBILE_SECURITY', ?)
                """)) {
            insert.setLong(1, id);
            insert.setLong(2, at);
            insert.setLong(3, id);
            insert.setLong(4, at);
            insert.executeUpdate();
        }
    }

    public void resolveViolation( long runId, long number, ParkingViolation type, long at)
            throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE parking_simulation.sim_violation SET resolved_at = ?
                WHERE run_id = ? AND arrival_number = ? AND violation_type = ? AND resolved_at IS NULL
                """)) {
            update.setLong(1, at);
            update.setLong(2, runId);
            update.setLong(3, number);
            update.setString(4, type.name());
            update.executeUpdate();
        }
    }

    public String activeWrongSpot( long runId, long number) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT observed_spot_id FROM parking_simulation.sim_violation
                WHERE run_id = ? AND arrival_number = ? AND violation_type = 'UNAUTHORIZED_PARKING'
                    AND resolved_at IS NULL
                """)) {
            query.setLong(1, runId);
            query.setLong(2, number);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SQLException("Missing active unauthorized parking violation");
                return rows.getString(1);
            }
        }
    }    public AllocationRequest pendingRequest(long run, long session) throws SQLException {
        try (var q = connection.prepareStatement("""
                SELECT s.*,IF(g.session_id IS NULL OR g.departure_flight IS NOT NULL,f.direction,NULL) AS direction,
                    f.scheduled_at,f.flight_number,f.airline_code,f.remote_airport_code FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_flight f ON f.flight_id=s.flight_id
                LEFT JOIN parking_simulation.sim_entry_gate g ON g.session_id=s.session_id WHERE s.session_id=? AND s.run_id=? AND s.state='PENDING'
                """)) {
            q.setLong(1, session); q.setLong(2, run);
            try (var r = q.executeQuery()) {
                if (!r.next()) throw new SQLException("Closed-bay rerouting requires a pending session");
                var driver = new AllocationRequest.Driver(r.getString("user_id"), r.getString("identity_ref"), UserType.valueOf(r.getString("user_category")),
                        r.getBoolean("identity_verified"), r.getString("plate"), VehicleType.valueOf(r.getString("vehicle_type")), r.getString("subscription_number"),
                        Long.MIN_VALUE, Long.MAX_VALUE, r.getBoolean("subscription_valid"));
                var flight = new AllocationRequest.FlightChoice(r.getLong("flight_id"), r.getString("terminal_id"),
                        "DEPARTURE".equals(r.getString("direction")), r.getLong("scheduled_at"), r.getString("flight_number"),
                        r.getString("airline_code"), r.getString("remote_airport_code"));
                return new AllocationRequest(driver, new Dimensions(r.getInt("width_cm"), r.getInt("length_cm"), r.getInt("height_cm")),
                        flight, r.getBoolean("subscription_valid"), r.getBoolean("electric"), r.getBoolean("charging_required"), r.getBoolean("accessible_required"),
                        r.getLong("expected_seconds"));
            }
        }
    }

    public List<ZoneLoad> zoneLoads(long run,long at) throws SQLException {
        var loads=new ArrayList<ZoneLoad>();
        try(var q=connection.prepareStatement("""
                SELECT lane.zone_id,COUNT(*),SUM(spot.status IN ('PENDING','OCCUPIED','UNAUTHORIZED','OVERTIME','BOOKED')
                    OR EXISTS(SELECT 1 FROM parking_simulation.sim_reservation r WHERE r.run_id=? AND r.spot_id=spot.spot_id
                        AND r.state='HELD' AND r.held_at<=?))
                FROM mia_parking_spot spot JOIN mia_parking_lane lane ON lane.lane_id=spot.lane_id
                GROUP BY lane.zone_id ORDER BY lane.zone_id
                """)) {
            q.setLong(1,run); q.setLong(2,at);
            try(var rows=q.executeQuery()) { while(rows.next()) loads.add(new ZoneLoad(rows.getString(1),rows.getInt(3),rows.getInt(2))); }
        }
        return loads;
    }
    public boolean warningActive(long run,String zone) throws SQLException {
        try(var q=connection.prepareStatement("INSERT IGNORE INTO parking_simulation.sim_zone_pressure VALUES (?,?,FALSE)")) {
            q.setLong(1,run); q.setString(2,zone); q.executeUpdate();
        }
        try(var q=connection.prepareStatement("SELECT warning_active FROM parking_simulation.sim_zone_pressure WHERE run_id=? AND zone_id=? FOR UPDATE")) {
            q.setLong(1,run); q.setString(2,zone);
            try(var rows=q.executeQuery()) { if(!rows.next()) throw new SQLException("Missing zone warning state"); return rows.getBoolean(1); }
        }
    }
    public void zoneNotice(long run,long at,ZoneLoad load) throws SQLException {
        try(var q=connection.prepareStatement("INSERT INTO parking_simulation.sim_zone_notice (run_id,zone_id,detected_at,recipient,occupied_or_committed,capacity) VALUES (?,?,?,?,?,?)")) {
            for(String recipient:List.of("CONTROL_CENTER","MOBILE_SECURITY")) {
                q.setLong(1,run);q.setString(2,load.zone());q.setLong(3,at);q.setString(4,recipient);q.setInt(5,load.committed());q.setInt(6,load.capacity());q.addBatch();
            }
            q.executeBatch();
        }
    }
    public void warningActive(long run,String zone,boolean active) throws SQLException {
        try(var q=connection.prepareStatement("UPDATE parking_simulation.sim_zone_pressure SET warning_active=? WHERE run_id=? AND zone_id=?")) {
            q.setBoolean(1,active);q.setLong(2,run);q.setString(3,zone);q.executeUpdate();
        }
    }
}
