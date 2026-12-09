/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance;

import java.sql.*;
import org.example.maintenance.Maintenance.Fault;

/** Durable physical-device scenario queue, kept separate from the allocation and billing algorithms. */
public final class SimulatedDeviceEvents {
    private SimulatedDeviceEvents() { }
    public static Fault next(Connection c, long run) throws SQLException {
        try (var q = c.prepareStatement("SELECT event_id,executes_at,spot_id,component,reason FROM parking_simulation.maintenance_fault_event WHERE run_id=? AND NOT processed AND NOT cancelled ORDER BY executes_at,event_id LIMIT 1")) {
            q.setLong(1, run);
            try (var r = q.executeQuery()) { return r.next() ? new Fault(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5)) : null; }
        }
    }
    public static long lockClock(Connection c, long run) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT virtual_at FROM parking_simulation.sim_run r WHERE r.run_id=? AND r.layout_database=DATABASE()
                  AND r.run_id=(SELECT MAX(run_id) FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=r.airport_id)
                FOR UPDATE
                """)) {
            q.setLong(1, run);
            try (var r = q.executeQuery()) { if (!r.next()) throw new SQLException("Run changed; reopen the airport simulation"); return r.getLong(1); }
        }
    }
}
