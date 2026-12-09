package org.example.settlement;

import java.sql.SQLException;
import org.example.settlement.Settlement.Result;
import org.example.settlement.Settlement.Status;

/** Independent simulated barrier/sensor adapter. It never intercepts or patches the legacy EXIT event. */
public final class SimulatedExitGate {
    private final SettlementService service;
    private Result permit;
    private String plate, gate;
    public SimulatedExitGate(SettlementService service) { this.service = service; }
    public Result request(String key, long session, String observedPlate, String gateId) throws SQLException {
        permit = null;
        Result result = service.requestExit(key, session, observedPlate, gateId);
        if (result.status() == Status.ALLOW) {
            var current = service.quote(session);
            if (!current.ready() || current.virtualAt() >= result.expiresAt())
                return new Result(key, Status.DENY, null, current.currency(), "Stored permit is expired or the live balance/state changed", null, null);
            permit = result; plate = observedPlate; gate = gateId;
        }
        return result;
    }
    public Result pass(String key) throws SQLException {
        if (permit == null) throw new IllegalStateException("Barrier is closed; request an exit permit first");
        Result current = permit; permit = null; // Any failed sensor check also returns the barrier to closed.
        return service.confirmPassage(key, current.reference(), plate, gate);
    }
    public String permitId() { return permit == null ? null : permit.reference(); }
    public void close() { permit = null; }
}
