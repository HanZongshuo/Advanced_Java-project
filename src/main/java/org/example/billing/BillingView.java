/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import org.example.billing.FeeQuote.SettlementRoute;
import org.example.model.User.UserType;

/** A bounded, read-only page of committed invoices and matching totals. */
public record BillingView(List<Invoice> invoices, long matchCount, List<CurrencyTotals> totals,
        Filter filter, Long asOf, boolean initialized) {
    public BillingView {
        invoices = List.copyOf(invoices); totals = List.copyOf(totals);
    }

    public static BillingView empty(Filter filter, Long asOf, boolean initialized) {
        return new BillingView(List.of(), 0, List.of(), filter, asOf, initialized);
    }

    public record Filter(String search, UserType category, SettlementRoute route, int page, int pageSize) {
        public Filter {
            search = search == null ? "" : search.strip().toUpperCase(Locale.ROOT);
            if (page < 0 || pageSize < 1 || pageSize > 200) throw new IllegalArgumentException("Invalid invoice page");
        }
        public boolean invoiceIdOnly() { return search.matches("#\\d+"); }
    }

    /** Currencies are deliberately not added together. Unknown parking amounts are excluded from the sum. */
    public record CurrencyTotals(String currency, long count, BigDecimal parkingAmount,
            BigDecimal discountAmount, BigDecimal coveredAmount, long reviewCount) { }
}
