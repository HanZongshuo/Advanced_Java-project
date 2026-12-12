/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation.demo;

import java.math.BigDecimal;
import java.sql.SQLException;
import org.example.settlement.PaymentGateway;
import org.example.settlement.Settlement.Method;
import org.example.settlement.Settlement.Result;
import org.example.settlement.SettlementService;

/** UI/test controller: select a simulated adapter, then call the outcome-free business API. */
public final class DemoSettlementService extends SettlementService {
    private final PaymentGateway configured;
    public DemoSettlementService(Connections connections,String airport,PaymentGateway gateway) { super(connections,airport,gateway);configured=gateway; }
    public DemoSettlementService(Connections connections,String airport,PaymentGateway gateway,long permitSeconds) { super(connections,airport,gateway,permitSeconds);configured=gateway; }
    public boolean simulationAvailable() { return configured instanceof SimulatedPaymentGateway; }
    private SettlementService selected(PaymentOutcome outcome) {
        java.util.Objects.requireNonNull(outcome);
        if(configured instanceof SimulatedPaymentGateway simulator) return usingGateway(simulator.withOutcome(outcome));
        if(outcome!=PaymentOutcome.APPROVE) throw new IllegalStateException("This provider has no demonstration outcome controls");
        return this;
    }
    public Result payDigital(String key,long session,BigDecimal expected,Method method,PaymentOutcome outcome) throws SQLException {
        return selected(outcome).payDigital(key,session,expected,method);
    }
    public Result debitSubscription(String key,long session,BigDecimal expected,PaymentOutcome outcome) throws SQLException {
        return selected(outcome).debitSubscription(key,session,expected);
    }
    public Result debitMonth(String key,String user,String month,String currency,PaymentOutcome outcome) throws SQLException {
        return selected(outcome).debitMonth(key,user,month,currency);
    }
}
