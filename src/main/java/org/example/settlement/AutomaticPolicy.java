package org.example.settlement;

import java.io.IOException;
import java.util.Properties;

/** Demonstration bank responses are replaceable; retry timing is persisted per simulation run. */
public record AutomaticPolicy(Scenario subscription, Scenario monthly, long subscriptionRetry,
                              long monthlyRetry, int maximumFailures) {
    public enum Scenario {
        APPROVE, DECLINE, ERROR, DECLINE_ONCE, ERROR_ONCE;
        public Settlement.Simulation response(int failures) {
            return switch (this) {
                case APPROVE -> Settlement.Simulation.APPROVE;
                case DECLINE -> Settlement.Simulation.DECLINE;
                case ERROR -> Settlement.Simulation.ERROR;
                case DECLINE_ONCE -> failures == 0 ? Settlement.Simulation.DECLINE : Settlement.Simulation.APPROVE;
                case ERROR_ONCE -> failures == 0 ? Settlement.Simulation.ERROR : Settlement.Simulation.APPROVE;
            };
        }
    }
    public AutomaticPolicy {
        java.util.Objects.requireNonNull(subscription); java.util.Objects.requireNonNull(monthly);
        if (subscriptionRetry < 1 || subscriptionRetry > 86400 || monthlyRetry < 1 || monthlyRetry > 86400
                || maximumFailures < 1 || maximumFailures > 10) throw new IllegalArgumentException("Invalid automatic collection retry rules");
    }
    public static AutomaticPolicy defaults() throws IOException {
        var p = new Properties();
        try (var input = AutomaticPolicy.class.getResourceAsStream("/automatic-settlement.properties")) {
            if (input == null) throw new IOException("Missing automatic-settlement.properties"); p.load(input);
        }
        return new AutomaticPolicy(Scenario.valueOf(p.getProperty("subscription.scenario")), Scenario.valueOf(p.getProperty("monthly.scenario")),
                Long.parseLong(p.getProperty("subscription.retry.seconds")), Long.parseLong(p.getProperty("monthly.retry.seconds")),
                Integer.parseInt(p.getProperty("maximum.failed.attempts")));
    }
}
