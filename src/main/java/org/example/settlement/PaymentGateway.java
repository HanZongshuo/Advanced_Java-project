/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import java.math.BigDecimal;
import org.example.settlement.Settlement.Method;
import org.example.settlement.Settlement.Status;

/** Payment facts and provider response. Demonstration outcomes are not request data. */
public interface PaymentGateway {
    record Request(String idempotencyKey,BigDecimal amount,String currency,Method method) { }
    record Response(Status status,String reference,String message) { }
    Response charge(Request request);
}
