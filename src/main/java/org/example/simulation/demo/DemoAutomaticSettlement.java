/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation.demo;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import org.example.settlement.AutomaticSettlement;
import org.example.settlement.SettlementService;

/** Simulation administration is separate from automatic debit and monthly-ledger business commands. */
public final class DemoAutomaticSettlement extends AutomaticSettlement {
    public record DemoSnapshot(long run,long at,AutomaticDemoPolicy policy,List<Job> jobs) { }
    public DemoAutomaticSettlement(SettlementService.Connections connections,String airport) { super(connections,airport); }
    public DemoSnapshot demoSnapshot() throws SQLException {
        try(var c=connections.open()) {
            c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
            var core=readSnapshot(c);
            try(var q=c.prepareStatement("SELECT subscription_scenario,monthly_scenario FROM parking_simulation.settlement_auto_policy WHERE run_id=?")) {
                q.setLong(1,core.run());
                try(var rows=q.executeQuery()) {
                    if(!rows.next())throw new SQLException("Missing bank demonstration settings");
                    var p=core.policy();
                    var policy=new AutomaticDemoPolicy(AutomaticDemoPolicy.Scenario.valueOf(rows.getString(1)),
                            AutomaticDemoPolicy.Scenario.valueOf(rows.getString(2)),p.subscriptionRetry(),p.monthlyRetry(),p.maximumFailures());
                    c.commit();return new DemoSnapshot(core.run(),core.at(),policy,core.jobs());
                }
            }
        }
    }
    public void scenarios(long expectedRun, AutomaticDemoPolicy.Scenario subscription, AutomaticDemoPolicy.Scenario monthly) throws SQLException {
        Objects.requireNonNull(subscription); Objects.requireNonNull(monthly);
        command(expectedRun, (c, clock) -> {
            try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_auto_policy SET subscription_scenario=?,monthly_scenario=?,updated_at=? WHERE run_id=?")) {
                q.setString(1, subscription.name()); q.setString(2, monthly.name()); q.setLong(3, clock.at()); q.setLong(4, clock.run());
                if (q.executeUpdate() != 1) throw new SQLException("Automatic policy is missing");
            }
        });
    }
}
