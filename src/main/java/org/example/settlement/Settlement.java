package org.example.settlement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.example.billing.FeeQuote.SettlementRoute;

/** Value types for the additive, simulated settlement module. All times are virtual UTC seconds. */
public final class Settlement {
    private Settlement() { }
    public static final BigDecimal ZERO = new BigDecimal("0.00");
    public enum Method { BANK_CARD, MOBILE_PAYMENT, SUBSCRIPTION_CARD, AUTOMATIC_DEBIT }
    public enum Simulation { APPROVE, DECLINE, ERROR }
    public enum Status { SUCCESS, DECLINED, ERROR, NOTHING_DUE, ALLOW, DENY, PASSED }
    public record Fine(long id, String type, BigDecimal recorded, BigDecimal payable, boolean waived) { }
    public record Quote(long sessionId, String plate, String userId, String category, String sourceState,
            String currency, SettlementRoute route, BigDecimal parking, BigDecimal fines,
            BigDecimal digitalPaid, BigDecimal automaticPaid, BigDecimal digitalDue, BigDecimal automaticDue,
            boolean monthlyPosted, boolean monthlyPaid, boolean passed, String blocked, List<Fine> items,
            String billingMonth, long virtualAt) {
        public Quote { items = List.copyOf(items); }
        public boolean ready() { return blocked == null && digitalDue.signum() == 0 && automaticDue.signum() == 0; }
    }
    public record Result(String operationId, Status status, BigDecimal amount, String currency,
            String message, String reference, Long expiresAt) { }
    public record Row(long sessionId, String plate, String category, String sourceState) { }

    public static BigDecimal money(BigDecimal amount) {
        if (amount == null || amount.signum() < 0 || amount.precision() - amount.scale() > 28)
            throw new IllegalArgumentException("Invalid amount");
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }
}
