/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import org.example.billing.FeeQuote.SettlementRoute;

/** Pure calculation: no database, wall clock, UI, payment or simulation dependencies. */
public final class FeeCalculator {
    private static final long HOUR = 3600, DAY = 24 * HOUR, WEEK = 7 * DAY;
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final TariffPolicy policy;

    public FeeCalculator(TariffPolicy policy) { this.policy = Objects.requireNonNull(policy); }

    public FeeQuote calculate(BillingContext context) {
        Objects.requireNonNull(context);
        long weeks = context.billableSeconds() / WEEK, remainder = context.billableSeconds() % WEEK;
        long hours = 0, days = 0;
        BigDecimal tail;
        if (remainder < DAY) {
            hours = (remainder + HOUR - 1) / HOUR;
            tail = TariffPolicy.charge(hours, policy.hourlyBands());
            if (policy.capHourlyAtFirstDay()) tail = tail.min(TariffPolicy.charge(1, policy.dailyBands()));
        } else {
            days = (remainder + DAY - 1) / DAY;
            tail = TariffPolicy.charge(days, policy.dailyBands());
            if (policy.capDailyAtWeek()) tail = tail.min(policy.weeklyPrice());
        }
        BigDecimal base = policy.weeklyPrice().multiply(BigDecimal.valueOf(weeks)).add(tail);
        BigDecimal discountRate = BigDecimal.ZERO;
        BigDecimal covered = ZERO;
        SettlementRoute route = SettlementRoute.DIGITAL_PAYMENT;
        if (!context.identityVerified()) return review(weeks, days, hours, base, "IDENTITY_NOT_VERIFIED");
        switch (context.category()) {
            case OCCASIONAL -> { }
            case SUBSCRIBER -> {
                if (context.hasValidSubscription()) {
                    discountRate = new BigDecimal("0.20"); route = SettlementRoute.AUTOMATIC_DEBIT;
                }
            }
            case AIRPORT_EMPLOYEE -> {
                if (context.billableSeconds() < DAY) discountRate = new BigDecimal("0.50");
                route = SettlementRoute.MONTHLY_ACCOUNT;
            }
            case AIRLINE_STAFF -> { discountRate = new BigDecimal("0.50"); route = SettlementRoute.MONTHLY_ACCOUNT; }
            case PROFESSIONAL_TRANSPORT_OPERATOR -> {
                if (!context.hasValidSubscription()) return review(weeks, days, hours, base, "PROFESSIONAL_SUBSCRIPTION_REQUIRED");
                if (context.billableSeconds() > DAY) return review(weeks, days, hours, base, "PROFESSIONAL_STAY_EXCEEDS_24_HOURS");
                covered = base; route = SettlementRoute.SUBSCRIPTION_COVERED;
            }
        }
        BigDecimal discount = base.multiply(discountRate).setScale(2, RoundingMode.HALF_UP);
        return new FeeQuote(weeks, days, hours, base, discount, covered, base.subtract(discount).subtract(covered), route, null);
    }

    private static FeeQuote review(long weeks, long days, long hours, BigDecimal base, String reason) {
        // No over-limit tariff is specified by the assignment. Do not invent a zero or punitive charge.
        return new FeeQuote(weeks, days, hours, base, ZERO, ZERO, null, SettlementRoute.REVIEW_REQUIRED, reason);
    }
}
