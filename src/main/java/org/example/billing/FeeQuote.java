/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.math.BigDecimal;

/** Parking fee only. Fines, payment execution and exit authorization are separate stages. */
public record FeeQuote(long fullWeeks, long tailDays, long tailHours, BigDecimal baseAmount,
        BigDecimal discountAmount, BigDecimal subscriptionCoveredAmount, BigDecimal parkingAmount,
        SettlementRoute settlementRoute, String reviewReason) {
    public enum SettlementRoute {
        DIGITAL_PAYMENT, AUTOMATIC_DEBIT, MONTHLY_ACCOUNT, SUBSCRIPTION_COVERED, REVIEW_REQUIRED
    }
    public boolean requiresReview() { return reviewReason != null; }
}
