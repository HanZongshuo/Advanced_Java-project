/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import java.sql.Connection;
import java.sql.SQLException;

public final class AirportExitIntegration {
    private AirportExitIntegration() { }
    public static boolean enabled() { return Boolean.parseBoolean(System.getProperty("parking.localSettlement", "true")); }

    public static boolean attempt(Connection c, String airport, long run, long at, long session, String plate) throws SQLException {
        if (AutomaticSettlement.enabled()) AutomaticSettlement.atExit(c, airport, run, at, session, plate);
        var service = new SettlementService(() -> { throw new SQLException("Use the airport event connection"); }, airport, PaymentGateway.simulated());
        var result = service.completeAirportExit(c, run, at, session, plate, "EXIT-1");
        boolean passed = result.status() == Settlement.Status.PASSED;
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_airport_gate
                (session_id,gate_id,arrived_at,checked_at,state,message) VALUES (?,'EXIT-1',?,?,?,?)
                ON DUPLICATE KEY UPDATE checked_at=VALUES(checked_at),state=VALUES(state),message=VALUES(message)
                """)) {
            q.setLong(1, session); q.setLong(2, at); q.setLong(3, at);
            q.setString(4, passed ? "PASSED" : "WAITING"); q.setString(5, result.message()); q.executeUpdate();
        }
        return passed;
    }
}
