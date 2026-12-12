/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation.demo;

import java.sql.Connection;
import java.sql.SQLException;
import org.example.settlement.AutomaticPaymentProvider;
import org.example.settlement.PaymentGateway;
import org.example.settlement.Settlement;
import org.example.settlement.Settlement.Status;

/** Fixed per-operation outcomes avoid mutable global settings and concurrent test interference. */
public final class SimulatedPaymentGateway implements PaymentGateway,AutomaticPaymentProvider {
    private final PaymentOutcome outcome;
    public SimulatedPaymentGateway() { this(PaymentOutcome.APPROVE); }
    public SimulatedPaymentGateway(PaymentOutcome outcome) { this.outcome=java.util.Objects.requireNonNull(outcome); }
    public SimulatedPaymentGateway withOutcome(PaymentOutcome selected) { return new SimulatedPaymentGateway(selected); }
    @Override public void initializeRun(Connection c, long run) throws SQLException {
        final AutomaticDemoPolicy policy;
        try { policy = AutomaticDemoPolicy.defaults(); }
        catch (java.io.IOException error) { throw new SQLException("Cannot load bank demonstration settings", error); }
        try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_auto_policy SET subscription_scenario=?,monthly_scenario=? WHERE run_id=?")) {
            q.setString(1, policy.subscription().name()); q.setString(2, policy.monthly().name()); q.setLong(3, run);
            if (q.executeUpdate() != 1) throw new SQLException("Missing bank demonstration settings");
        }
    }
    @Override public Response charge(Request request) {
        if(Settlement.money(request.amount()).signum()==0) throw new IllegalArgumentException("A charge must be positive");
        return switch(outcome) {
            case APPROVE -> new Response(Status.SUCCESS,"SIM-"+request.idempotencyKey(),"Simulated payment approved");
            case DECLINE -> new Response(Status.DECLINED,null,"Simulated payment declined; no money collected");
            case ERROR -> new Response(Status.ERROR,null,"Simulated provider unavailable; no money collected");
        };
    }
    @Override public PaymentGateway forAttempt(Connection c,Attempt attempt) throws SQLException {
        try(var q=c.prepareStatement("SELECT subscription_scenario,monthly_scenario FROM parking_simulation.settlement_auto_policy WHERE run_id=?")) {
            q.setLong(1,attempt.run());
            try(var rows=q.executeQuery()) {
                if(!rows.next()) throw new SQLException("Missing bank demonstration settings");
                var scenario=AutomaticDemoPolicy.Scenario.valueOf(rows.getString(attempt.kind().equals("SUBSCRIPTION")?1:2));
                return withOutcome(scenario.response(attempt.failures()));
            }
        }
    }
}
