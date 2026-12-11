/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.util.Objects;
import org.example.model.User.UserType;

/** Snapshot of an existing parking session; timestamps are persisted virtual UTC epoch seconds. */
public record BillingContext(long sessionId, long runId, String userId, String plate, UserType category,
        boolean identityVerified, String subscriptionNumber, boolean subscriptionValid,
        long parkedAt, long leftSpotAt, long billableSeconds) {
    public BillingContext {
        if (sessionId <= 0 || runId <= 0 || userId == null || userId.isBlank() || plate == null || plate.isBlank())
            throw new IllegalArgumentException("Session, run, user and plate are required");
        Objects.requireNonNull(category, "category");
        if (billableSeconds < 0 || Math.subtractExact(leftSpotAt, parkedAt) != billableSeconds)
            throw new IllegalArgumentException("Billable seconds must match actual parking timestamps");
    }
    public boolean hasValidSubscription() {
        return subscriptionValid && subscriptionNumber != null && !subscriptionNumber.isBlank();
    }
}
