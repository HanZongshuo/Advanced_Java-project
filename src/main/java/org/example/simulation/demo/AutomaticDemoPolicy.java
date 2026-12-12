/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation.demo;

import java.io.IOException;
import java.util.Properties;

public record AutomaticDemoPolicy(Scenario subscription, Scenario monthly, long subscriptionRetry,
                              long monthlyRetry, int maximumFailures) {
    public enum Scenario {
        APPROVE, DECLINE, ERROR, DECLINE_ONCE, ERROR_ONCE;
        public PaymentOutcome response(int failures) {
            return switch (this) {
                case APPROVE -> PaymentOutcome.APPROVE;
                case DECLINE -> PaymentOutcome.DECLINE;
                case ERROR -> PaymentOutcome.ERROR;
                case DECLINE_ONCE -> failures == 0 ? PaymentOutcome.DECLINE : PaymentOutcome.APPROVE;
                case ERROR_ONCE -> failures == 0 ? PaymentOutcome.ERROR : PaymentOutcome.APPROVE;
            };
        }
    }
    public AutomaticDemoPolicy {
        java.util.Objects.requireNonNull(subscription); java.util.Objects.requireNonNull(monthly);
        if (subscriptionRetry < 1 || subscriptionRetry > 86400 || monthlyRetry < 1 || monthlyRetry > 86400
                || maximumFailures < 1 || maximumFailures > 10) throw new IllegalArgumentException("Invalid automatic collection retry rules");
    }
    public static AutomaticDemoPolicy defaults() throws IOException {
        var p = new Properties();
        try (var input = AutomaticDemoPolicy.class.getResourceAsStream("/automatic-settlement.properties")) {
            if (input == null) throw new IOException("Missing automatic-settlement.properties"); p.load(input);
        }
        return new AutomaticDemoPolicy(Scenario.valueOf(p.getProperty("subscription.scenario")), Scenario.valueOf(p.getProperty("monthly.scenario")),
                Long.parseLong(p.getProperty("subscription.retry.seconds")), Long.parseLong(p.getProperty("monthly.retry.seconds")),
                Integer.parseInt(p.getProperty("maximum.failed.attempts")));
    }
}
