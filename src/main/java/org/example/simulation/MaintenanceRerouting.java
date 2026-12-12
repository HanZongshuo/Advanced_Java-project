/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.sql.*;
import java.util.*;
import org.example.maintenance.MaintenanceService;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;

final class MaintenanceRerouting {
    private static final int REROUTE_SECONDS = 30;
    private MaintenanceRerouting() { }
    static boolean redirect(Connection c, AirportConfiguration airport, long run, SimulationRunner.Event event, long session, String oldSpot) throws SQLException {
        if (!MaintenanceService.restricted(c, run, oldSpot)) return false;
        if (airport == null) throw new SQLException("Airport layout is required to reroute a closed bay");
        ArrivalSimulator.Request request;
        try (var q = c.prepareStatement("""
                SELECT s.*,IF(g.session_id IS NULL OR g.departure_flight IS NOT NULL,f.direction,NULL) AS direction,
                    f.scheduled_at,f.flight_number,f.airline_code,f.remote_airport_code FROM parking_simulation.sim_session s
                JOIN parking_simulation.sim_flight f ON f.flight_id=s.flight_id
                LEFT JOIN parking_simulation.sim_entry_gate g ON g.session_id=s.session_id WHERE s.session_id=? AND s.run_id=? AND s.state='PENDING'
                """)) {
            q.setLong(1, session); q.setLong(2, run);
            try (var r = q.executeQuery()) {
                if (!r.next()) throw new SQLException("Closed-bay rerouting requires a pending session");
                var driver = new ArrivalSimulator.Driver(r.getString("user_id"), r.getString("identity_ref"), UserType.valueOf(r.getString("user_category")),
                        r.getBoolean("identity_verified"), r.getString("plate"), VehicleType.valueOf(r.getString("vehicle_type")), r.getString("subscription_number"),
                        Long.MIN_VALUE, Long.MAX_VALUE, r.getBoolean("subscription_valid"));
                var flight = new ArrivalSimulator.FlightChoice(r.getLong("flight_id"), r.getString("terminal_id"),
                        "DEPARTURE".equals(r.getString("direction")), r.getLong("scheduled_at"), r.getString("flight_number"),
                        r.getString("airline_code"), r.getString("remote_airport_code"));
                request = new ArrivalSimulator.Request(driver, new Dimensions(r.getInt("width_cm"), r.getInt("length_cm"), r.getInt("height_cm")),
                        flight, r.getBoolean("subscription_valid"), r.getBoolean("electric"), r.getBoolean("charging_required"), r.getBoolean("accessible_required"),
                        r.getLong("expected_seconds"), 1, REROUTE_SECONDS);
            }
        }
        var states = new HashMap<String, SpotStatus>();
        try (var q = c.createStatement(); var r = q.executeQuery("SELECT spot_id,status FROM mia_parking_spot")) {
            while (r.next()) states.put(r.getString(1), SpotStatus.valueOf(r.getString(2)));
        }
        for (String held : Reservations.active(c, run, event.at()).keySet()) states.replace(held, SpotStatus.AVAILABLE, SpotStatus.BOOKED);
        boolean accessibleAuthorized=org.example.security.AccessibilityService.authorized(c,run,request.driver().id(),request.driver().plate(),event.at());
        var replacement = new SpotAllocator(airport).recommend(request, event.at(), states, null, LaneClosures.active(c, run, event.at()).keySet(),accessibleAuthorized);
        if (replacement != null) {
            if (!ParkingLifecycleSimulator.changeSpot(c, replacement.spotId(), SpotStatus.AVAILABLE, SpotStatus.PENDING)) throw new SQLException("Replacement bay changed");
            try (var q = c.prepareStatement("UPDATE parking_simulation.sim_session SET spot_id=?,recommendation_score=? WHERE session_id=? AND state='PENDING' AND spot_id=?")) {
                q.setString(1, replacement.spotId()); q.setDouble(2, replacement.score()); q.setLong(3, session); q.setString(4, oldSpot);
                if (q.executeUpdate() != 1) throw new SQLException("Pending session changed during reroute");
            }
            if (states.get(oldSpot) == SpotStatus.PENDING
                    && !ParkingLifecycleSimulator.changeSpot(c, oldSpot, SpotStatus.PENDING, SpotStatus.UNAVAILABLE)) throw new SQLException("Original assigned bay changed");
            MaintenanceService.recordReroute(c, run, event.at(), oldSpot, session, replacement.spotId());
        } else MaintenanceService.recordReroute(c, run, event.at(), oldSpot, session, null);
        long retry = event.at() + REROUTE_SECONDS;
        SimulationRunner.deferMovement(c, event, retry);
        try (var q = c.prepareStatement("UPDATE parking_simulation.sim_compliance_event SET executes_at=? WHERE run_id=? AND reference_number=? AND event_type='CHECK_ENTRY' AND NOT processed")) {
            q.setLong(1, retry + ParkingEnforcement.ENTRY_GRACE_SECONDS); q.setLong(2, run); q.setLong(3, event.reference()); q.executeUpdate();
        }
        return true;
    }
}
