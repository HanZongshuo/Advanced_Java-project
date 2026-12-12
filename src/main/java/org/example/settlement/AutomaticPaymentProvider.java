/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import java.sql.Connection;
import java.sql.SQLException;

/** Optional adapter capability for transaction-scoped automatic collection configuration. */
public interface AutomaticPaymentProvider {
    record Attempt(long run,String kind,int failures) { }
    default void initializeRun(Connection transaction, long run) throws SQLException { }
    PaymentGateway forAttempt(Connection transaction,Attempt attempt) throws SQLException;
}
