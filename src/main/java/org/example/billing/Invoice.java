/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

/** Issued invoices are immutable. Settlement execution belongs to the next module stage. */
public record Invoice(BillingContext context, String policyId, String policySnapshot, String currency,
        boolean demonstration, FeeQuote quote, long issuedAt) {
    public Invoice {
        if (context == null || policyId == null || policySnapshot == null || currency == null || quote == null
                || issuedAt < context.leftSpotAt()) throw new IllegalArgumentException("Invalid invoice");
    }
}
