package org.example.settlement;

import java.math.BigDecimal;
import org.example.settlement.Settlement.Method;
import org.example.settlement.Settlement.Simulation;
import org.example.settlement.Settlement.Status;

/** Replaceable payment port. The bundled implementation simulates payments without external side effects. */
public interface PaymentGateway {
    record Request(String idempotencyKey, BigDecimal amount, String currency, Method method, Simulation simulation) { }
    record Response(Status status, String reference, String message) { }
    Response charge(Request request);

    static PaymentGateway simulated() {
        return request -> {
            if (Settlement.money(request.amount()).signum() == 0) throw new IllegalArgumentException("A charge must be positive");
            return switch (request.simulation()) {
                case APPROVE -> new Response(Status.SUCCESS, "SIM-" + request.idempotencyKey(), "Simulated payment approved");
                case DECLINE -> new Response(Status.DECLINED, null, "Simulated payment declined; no money collected");
                case ERROR -> new Response(Status.ERROR, null, "Simulated provider unavailable; no money collected");
            };
        };
    }
}
