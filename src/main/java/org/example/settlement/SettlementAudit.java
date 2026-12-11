/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import java.sql.Connection;
import java.sql.SQLException;

final class SettlementAudit {
    record Request(String method, String month, String observedPlate, String gate, String permit) { }

    static void record(Connection c, String key, String airport, long run, long at, Long session,
                       String user, Request request) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_operation_context
                (operation_id,layout_database,airport_id,run_id,virtual_at,user_id,
                 payment_method,billing_month,observed_plate,gate_id)
                VALUES (?,DATABASE(),?,?,?,?,?,?,?,?)
                """)) {
            q.setString(1, key); q.setString(2, airport); q.setLong(3, run); q.setLong(4, at);
            q.setString(5, user.isEmpty() ? null : user); q.setString(6, request.method());
            q.setString(7, request.month()); q.setString(8, request.observedPlate()); q.setString(9, request.gate());
            q.executeUpdate();
        }
        if (session != null) attach(c, key, session, run);
        if (request.permit() != null) {
            try (var q = c.prepareStatement("SELECT session_id FROM parking_simulation.settlement_gate_permit WHERE permit_id=?")) {
                q.setString(1, request.permit());
                try (var r = q.executeQuery()) { if (r.next()) attach(c, key, r.getLong(1), run); }
            }
        }
    }

    private static void attach(Connection c, String key, long session, long run) throws SQLException {
        // Never attach the identity of an invoice from another airport/run to a denied request.
        try (var q = c.prepareStatement("""
                UPDATE parking_simulation.settlement_operation_context x
                JOIN parking_simulation.sim_session s ON s.session_id=? AND s.run_id=?
                SET x.session_id=s.session_id,x.user_id=s.user_id,x.plate=s.plate
                WHERE x.operation_id=?
                """)) {
            q.setLong(1, session); q.setLong(2, run); q.setString(3, key); q.executeUpdate();
        }
    }

    static void item(Connection c, String key, long session, java.math.BigDecimal amount, String currency) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_monthly_attempt_item
                (operation_id,session_id,amount,currency) VALUES (?,?,?,?)
                """)) {
            q.setString(1, key); q.setLong(2, session); q.setBigDecimal(3, amount); q.setString(4, currency); q.executeUpdate();
        }
    }

    /** Recover only historical records whose scope is provable; never guess a missing payment method. */
    static void backfill(Connection c) throws SQLException {
        try (var q = c.createStatement()) {
            q.executeUpdate("""
                INSERT IGNORE INTO parking_simulation.settlement_operation_context
                (operation_id,layout_database,airport_id,run_id,session_id,user_id,plate,virtual_at)
                SELECT o.operation_id,r.layout_database,r.airport_id,r.run_id,s.session_id,s.user_id,s.plate,o.virtual_at
                FROM parking_simulation.settlement_operation o
                JOIN parking_simulation.sim_session s ON s.session_id=o.session_id
                JOIN parking_simulation.sim_run r ON r.run_id=s.run_id
                WHERE r.layout_database=DATABASE()
                  AND o.operation_kind IN ('DIGITAL','AUTOMATIC','GATE_REQUEST')
                  AND o.status IN ('SUCCESS','DECLINED','ERROR','NOTHING_DUE','ALLOW')
                """);
            q.executeUpdate("""
                INSERT IGNORE INTO parking_simulation.settlement_operation_context
                (operation_id,layout_database,airport_id,run_id,session_id,user_id,plate,observed_plate,gate_id,virtual_at)
                SELECT o.operation_id,r.layout_database,r.airport_id,r.run_id,s.session_id,s.user_id,s.plate,p.plate,p.gate_id,o.virtual_at
                FROM parking_simulation.settlement_operation o
                JOIN parking_simulation.settlement_gate_permit p ON p.permit_id=o.provider_reference
                JOIN parking_simulation.sim_session s ON s.session_id=p.session_id
                JOIN parking_simulation.sim_run r ON r.run_id=s.run_id
                WHERE r.layout_database=DATABASE() AND o.operation_kind='GATE_PASS' AND o.status='PASSED'
                """);
            q.executeUpdate("""
                INSERT IGNORE INTO parking_simulation.settlement_operation_context
                (operation_id,layout_database,airport_id,run_id,user_id,billing_month,payment_method,virtual_at)
                SELECT o.operation_id,MIN(r.layout_database),MIN(r.airport_id),MIN(r.run_id),
                       MIN(e.user_id),MIN(e.billing_month),'AUTOMATIC_DEBIT',o.virtual_at
                FROM parking_simulation.settlement_operation o
                JOIN parking_simulation.settlement_monthly_entry e ON e.paid_operation=o.operation_id
                JOIN parking_simulation.billing_invoice i ON i.session_id=e.session_id
                JOIN parking_simulation.sim_run r ON r.run_id=i.run_id
                WHERE o.operation_kind='MONTHLY' AND o.status='SUCCESS' AND o.subject=e.user_id AND o.currency=e.currency
                GROUP BY o.operation_id,o.virtual_at
                HAVING COUNT(DISTINCT r.run_id)=1 AND MIN(r.layout_database)=DATABASE()
                   AND COUNT(DISTINCT e.billing_month)=1
                   AND COUNT(DISTINCT e.user_id)=1 AND COUNT(DISTINCT e.currency)=1 AND SUM(e.amount)=MAX(o.amount)
                """);
            q.executeUpdate("""
                INSERT IGNORE INTO parking_simulation.settlement_monthly_attempt_item (operation_id,session_id,amount,currency)
                SELECT e.paid_operation,e.session_id,e.amount,e.currency
                FROM parking_simulation.settlement_monthly_entry e
                JOIN parking_simulation.settlement_operation_context x ON x.operation_id=e.paid_operation
                JOIN parking_simulation.settlement_operation o ON o.operation_id=x.operation_id
                JOIN parking_simulation.billing_invoice i ON i.session_id=e.session_id AND i.run_id=x.run_id
                WHERE x.layout_database=DATABASE() AND o.operation_kind='MONTHLY' AND o.status='SUCCESS'
                """);
        }
    }
}
