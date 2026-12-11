/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.example.billing.FeeQuote.SettlementRoute;
import org.example.model.User.UserType;

/** Executable business acceptance tests, using only JDK APIs. */
public final class FeeCalculatorTest {
    private static int assertions;
    public static void main(String[] args) throws Exception {
        TariffPolicy policy = TariffPolicy.loadDefault();
        FeeCalculator calculator = new FeeCalculator(policy);
        long[] seconds = { 0, 1, 3600, 3601, 7200, 7201, 21600, 21601, 86399, 86400, 86401,
                3 * 86400L, 3 * 86400L + 1, 6 * 86400L, 7 * 86400L - 1, 7 * 86400L,
                7 * 86400L + 1, 9 * 86400L, 16 * 86400L };
        String[] prices = { "0", "10", "10", "20", "20", "28", "52", "57", "60", "60", "110",
                "160", "205", "295", "300", "300", "310", "410", "710" };
        for (int i = 0; i < seconds.length; i++) {
            FeeQuote quote = calculator.calculate(context(UserType.OCCASIONAL, seconds[i], true, true));
            money(quote.parkingAmount(), prices[i], "ordinary fee at " + seconds[i] + "s");
            check(quote.settlementRoute() == SettlementRoute.DIGITAL_PAYMENT, "ordinary settlement route");
        }
        money(calculator.calculate(context(UserType.SUBSCRIBER, 7200, true, true)).parkingAmount(), "16", "20 percent subscriber discount");
        money(calculator.calculate(context(UserType.SUBSCRIBER, 7200, true, false)).parkingAmount(), "20", "expired subscription pays ordinary price");
        check(calculator.calculate(context(UserType.SUBSCRIBER, 7200, true, false)).settlementRoute() == SettlementRoute.DIGITAL_PAYMENT, "expired subscription has no auto-debit route");
        check(calculator.calculate(context(UserType.SUBSCRIBER, 7200, true, true)).settlementRoute() == SettlementRoute.AUTOMATIC_DEBIT, "subscriber auto-debit instruction");
        money(calculator.calculate(context(UserType.AIRPORT_EMPLOYEE, 86399, true, true)).parkingAmount(), "30", "airport staff under 24h");
        money(calculator.calculate(context(UserType.AIRPORT_EMPLOYEE, 86400, true, true)).parkingAmount(), "60", "airport staff exactly 24h has no discount");
        check(calculator.calculate(context(UserType.AIRPORT_EMPLOYEE, 7200, true, true)).settlementRoute() == SettlementRoute.MONTHLY_ACCOUNT, "staff monthly-account instruction");
        money(calculator.calculate(context(UserType.AIRLINE_STAFF, 16 * 86400L, true, true)).parkingAmount(), "355", "airline discount for long stay");
        FeeQuote covered = calculator.calculate(context(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86400, true, true));
        money(covered.parkingAmount(), "0", "valid operator plan covers exactly 24h");
        money(covered.subscriptionCoveredAmount(), "60", "coverage recorded separately from discount");
        check(covered.settlementRoute() == SettlementRoute.SUBSCRIPTION_COVERED, "covered route");
        FeeQuote operatorOvertime = calculator.calculate(context(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86401, true, true));
        check(operatorOvertime.parkingAmount() == null && operatorOvertime.requiresReview(), "undefined operator over-limit charge requires review");
        check(calculator.calculate(context(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 3600, true, false)).requiresReview(), "invalid operator subscription requires review");
        check(calculator.calculate(context(UserType.AIRLINE_STAFF, 3600, false, true)).requiresReview(), "unverified identity cannot obtain automatic staff benefit");

        // Check decimal rounding with an independently specified small tariff.
        TariffPolicy cents = new TariffPolicy("CENTS", "CNY", "Test decimal prices", true,
                List.of(new TariffPolicy.Band(Long.MAX_VALUE, new BigDecimal("0.03"))),
                List.of(new TariffPolicy.Band(Long.MAX_VALUE, new BigDecimal("2.00"))), new BigDecimal("10.00"), true, true);
        money(new FeeCalculator(cents).calculate(context(UserType.SUBSCRIBER, 1, true, true)).parkingAmount(), "0.02", "discount rounded to cents");

        String snapshot = policy.snapshot();
        check(TariffPolicy.load(new ByteArrayInputStream(snapshot.getBytes(StandardCharsets.UTF_8))).snapshot().equals(snapshot), "persisted policy is reproducible");
        expectBadPolicy(snapshot.replace("2:10.00,6:8.00", "6:10.00,2:8.00"));
        expectBadPolicy(snapshot.replace("10.00", "10.001"));
        expectBadPolicy(snapshot.replace("currency=CNY", "currency=invalid"));
        expectBadPolicy(snapshot.replace("cap.daily.at.week=true", "cap.daily.at.week=yes"));
        boolean invalidDuration = false;
        try { new BillingContext(1, 1, "U", "P", UserType.OCCASIONAL, true, null, false, 0, 100, 99); }
        catch (IllegalArgumentException expected) { invalidDuration = true; }
        check(invalidDuration, "stored duration must match actual timestamps");

        // With configured period caps, extending a stay cannot reduce the ordinary base price.
        BigDecimal previous = BigDecimal.ZERO;
        for (long at = 0; at <= 20 * 86400L; at += 1800) {
            BigDecimal amount = calculator.calculate(context(UserType.OCCASIONAL, at, true, true)).baseAmount();
            check(amount.compareTo(previous) >= 0, "nondecreasing ordinary fee at " + at); previous = amount;
        }
        System.out.println("PASS fee calculation: period boundaries, categories, eligibility, decimal rounding, config validation and " + assertions + " checks");
    }

    private static BillingContext context(UserType category, long seconds, boolean identity, boolean subscription) {
        return new BillingContext(1, 1, "U", "P", category, identity, subscription ? "SUB" : null, subscription, 1000, 1000 + seconds, seconds);
    }
    private static void money(BigDecimal actual, String expected, String label) { check(actual != null && actual.compareTo(new BigDecimal(expected)) == 0, label + ": expected " + expected + ", actual " + actual); }
    private static void check(boolean condition, String label) { assertions++; if (!condition) throw new AssertionError(label); }
    private static void expectBadPolicy(String text) throws IOException {
        try { TariffPolicy.load(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))); }
        catch (IOException expected) { assertions++; return; }
        throw new AssertionError("Invalid tariff was accepted");
    }
}
