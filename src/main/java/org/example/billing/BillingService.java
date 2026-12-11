/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/** Joins the existing parking event transaction, without committing or opening another connection. */
public final class BillingService {
    private final TariffPolicy policy;
    private final FeeCalculator calculator;
    private final BillingRepository repository = new BillingRepository();

    public BillingService(TariffPolicy policy) {
        this.policy = Objects.requireNonNull(policy); calculator = new FeeCalculator(policy);
    }

    public Invoice issue(Connection connection, long sessionId, long virtualAt) throws SQLException {
        // Lock the session even when its invoice does not yet exist; this serializes concurrent issuance.
        BillingContext context = repository.lockCompletedParking(connection, sessionId);
        var existing = repository.findForUpdate(connection, sessionId);
        if (existing.isPresent()) {
            if (!existing.get().context().equals(context)) throw new SQLException("Issued invoice conflicts with changed parking facts");
            return existing.get(); // Reuse the original tariff snapshot even if the configured policy changed.
        }
        if (virtualAt < context.leftSpotAt()) throw new SQLException("Invoice time cannot precede actual departure from the spot");
        Invoice invoice = new Invoice(context, policy.id(), policy.snapshot(), policy.currency(), policy.demonstration(),
                calculator.calculate(context), virtualAt);
        repository.insert(connection, invoice);
        return invoice;
    }
}
