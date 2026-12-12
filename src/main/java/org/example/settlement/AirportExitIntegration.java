/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import java.sql.Connection;
import java.sql.SQLException;
import org.example.device.ExitGate;

public final class AirportExitIntegration {
    private AirportExitIntegration() { }
    public static boolean enabled() { return Boolean.parseBoolean(System.getProperty("parking.localSettlement", "true")); }

    public static boolean attempt(Connection c, String airport, long run, long at, long session,
            ExitGate.Reading expected, ExitGate gate, PaymentGateway payments) throws SQLException {
        var observed = gate.capture(expected);
        String plate = observed.plate();
        String gateId = observed.gateId();
        if (AutomaticSettlement.enabled() && expected.plate().equals(plate)) {
            AutomaticSettlement.atExit(c, airport, run, at, session, plate, payments);
        }
        var service = new SettlementService(() -> { throw new SQLException("Use the airport event connection"); }, airport, payments);
        var result = service.completeAirportExit(c, run, at, session, plate, gateId, () -> {
            gate.open(gateId);
            try {
                if (!gate.isOpen(gateId)) throw new SQLException("Exit gate did not open");
            } finally {
                gate.close(gateId);
            }
        });
        boolean passed = result.status() == Settlement.Status.PASSED;
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_airport_gate
                (session_id,gate_id,arrived_at,checked_at,state,message) VALUES (?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE gate_id=VALUES(gate_id),checked_at=VALUES(checked_at),
                    state=VALUES(state),message=VALUES(message)
                """)) {
            q.setLong(1, session); q.setString(2, gateId); q.setLong(3, at); q.setLong(4, at);
            q.setString(5, passed ? "PASSED" : "WAITING"); q.setString(6, result.message()); q.executeUpdate();
        }
        return passed;
    }
}
