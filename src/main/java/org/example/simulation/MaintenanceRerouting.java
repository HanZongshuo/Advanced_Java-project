/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import org.example.application.MaintenanceReroutingService;
import org.example.model.AirportConfiguration;
import org.example.persistence.JdbcParkingStore;

final class MaintenanceRerouting {
    private static final int REROUTE_SECONDS=30;
    private MaintenanceRerouting() { }
    static boolean redirect(Connection c,AirportConfiguration airport,long run,SimulationRunner.Event event,long session,String oldSpot)
            throws SQLException {
        var store=new JdbcParkingStore(c);
        if(!store.restricted(run,oldSpot)) return false;
        if(airport==null) throw new SQLException("Airport layout is required to reroute a closed bay");
        var decision=new MaintenanceReroutingService(airport).redirect(store,run,event.at(),session,oldSpot,
                Reservations.active(c,run,event.at()).keySet(),LaneClosures.active(c,run,event.at()).keySet());
        if(!decision.restricted()) return false;
        long retry=event.at()+REROUTE_SECONDS;
        SimulationRunner.deferMovement(c,event,retry);
        try(var q=c.prepareStatement("UPDATE parking_simulation.sim_compliance_event SET executes_at=? WHERE run_id=? AND reference_number=? AND event_type='CHECK_ENTRY' AND NOT processed")) {
            q.setLong(1,retry+ParkingEnforcement.ENTRY_GRACE_SECONDS);q.setLong(2,run);q.setLong(3,event.reference());q.executeUpdate();
        }
        return true;
    }
}
