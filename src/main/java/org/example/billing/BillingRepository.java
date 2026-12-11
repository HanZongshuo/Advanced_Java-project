/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.example.model.User.UserType;
import org.example.billing.FeeQuote.SettlementRoute;

/** Standard JDBC only. The caller owns the connection and transaction. */
public final class BillingRepository {
    /** Snapshot query scoped to the airport AND its layout database; never returns another airport's invoices. */
    public BillingView readView(Connection connection, String airportId, Long asOf, BillingView.Filter filter) throws SQLException {
        if (connection.getAutoCommit()) throw new SQLException("Invoice page requires a consistent read transaction");
        if (asOf == null) return BillingView.empty(filter, null, false);
        try (var query = connection.createStatement(); var rows = query.executeQuery("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='parking_simulation'
                AND table_name IN ('sim_run','billing_invoice')
                """)) {
            rows.next(); if (rows.getInt(1) != 2) return BillingView.empty(filter, asOf, false);
        }
        String from = """
                FROM parking_simulation.billing_invoice i
                JOIN parking_simulation.sim_run r ON r.run_id=i.run_id
                WHERE r.layout_database=DATABASE() AND r.airport_id=? AND i.issued_at<=?
                  AND r.run_id=(SELECT MAX(latest.run_id) FROM parking_simulation.sim_run latest
                      WHERE latest.layout_database=r.layout_database AND latest.airport_id=r.airport_id)
                """;
        if (filter.invoiceIdOnly()) from += " AND CAST(i.session_id AS CHAR)=?";
        else if (!filter.search().isEmpty()) from += " AND (UPPER(i.plate) LIKE ? ESCAPE '!' OR CAST(i.session_id AS CHAR)=?)";
        if (filter.category() != null) from += " AND i.user_category=?";
        if (filter.route() != null) from += " AND i.settlement_route=?";
        List<BillingView.CurrencyTotals> totals = new ArrayList<>();
        long count = 0;
        try (var query = connection.prepareStatement("""
                SELECT i.currency,COUNT(*) AS invoice_count,
                    COALESCE(SUM(i.parking_amount),0) AS parking_sum,
                    COALESCE(SUM(i.discount_amount),0) AS discount_sum,
                    COALESCE(SUM(i.covered_amount),0) AS covered_sum,
                    SUM(CASE WHEN i.settlement_route='REVIEW_REQUIRED' THEN 1 ELSE 0 END) AS review_count
                """ + from + " GROUP BY i.currency ORDER BY i.currency")) {
            bindView(query, airportId, asOf, filter);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    long currencyCount = rows.getLong("invoice_count"); count += currencyCount;
                    totals.add(new BillingView.CurrencyTotals(rows.getString("currency"), currencyCount,
                            rows.getBigDecimal("parking_sum"), rows.getBigDecimal("discount_sum"),
                            rows.getBigDecimal("covered_sum"), rows.getLong("review_count")));
                }
            }
        }
        List<Invoice> invoices = new ArrayList<>();
        try (var query = connection.prepareStatement("SELECT i.* " + from + " ORDER BY i.issued_at DESC,i.session_id DESC LIMIT ? OFFSET ?")) {
            int next = bindView(query, airportId, asOf, filter);
            query.setInt(next++, filter.pageSize()); query.setLong(next, (long) filter.page() * filter.pageSize());
            try (var rows = query.executeQuery()) { while (rows.next()) invoices.add(read(rows)); }
        }
        return new BillingView(invoices, count, totals, filter, asOf, true);
    }

    private static int bindView(PreparedStatement query, String airportId, long asOf, BillingView.Filter filter) throws SQLException {
        int next = 1; query.setString(next++, airportId); query.setLong(next++, asOf);
        if (filter.invoiceIdOnly()) query.setString(next++, filter.search().substring(1));
        else if (!filter.search().isEmpty()) {
            String escaped = filter.search().replace("!", "!!").replace("%", "!%").replace("_", "!_");
            query.setString(next++, "%" + escaped + "%"); query.setString(next++, filter.search());
        }
        if (filter.category() != null) query.setString(next++, filter.category().name());
        if (filter.route() != null) query.setString(next++, filter.route().name());
        return next;
    }

    BillingContext lockCompletedParking(Connection connection, long sessionId) throws SQLException {
        if (connection.getAutoCommit()) throw new SQLException("Invoice issuance requires an existing transaction");
        try (var query = connection.prepareStatement("""
                SELECT run_id, user_id, plate, user_category, identity_verified, subscription_number,
                       subscription_valid, parked_at, left_spot_at, billable_seconds, state
                FROM parking_simulation.sim_session WHERE session_id = ? FOR UPDATE
                """)) {
            query.setLong(1, sessionId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SQLException("Unknown parking session: " + sessionId);
                String state = rows.getString("state");
                if (!state.equals("LEFT_SPOT") && !state.equals("EXITED"))
                    throw new SQLException("An invoice can only be issued after the vehicle vacates its spot");
                Long parked = rows.getObject("parked_at", Long.class), left = rows.getObject("left_spot_at", Long.class);
                Long seconds = rows.getObject("billable_seconds", Long.class);
                if (parked == null || left == null || seconds == null) throw new SQLException("Missing actual parking duration");
                try {
                    return new BillingContext(sessionId, rows.getLong("run_id"), rows.getString("user_id"), rows.getString("plate"),
                            UserType.valueOf(rows.getString("user_category")), rows.getBoolean("identity_verified"),
                            rows.getString("subscription_number"), rows.getBoolean("subscription_valid"), parked, left, seconds);
                } catch (IllegalArgumentException | ArithmeticException e) { throw new SQLException("Inconsistent parking session", e); }
            }
        }
    }

    public Optional<Invoice> find(Connection connection, long sessionId) throws SQLException {
        return find(connection, sessionId, false);
    }

    Optional<Invoice> findForUpdate(Connection connection, long sessionId) throws SQLException {
        return find(connection, sessionId, true);
    }

    private Optional<Invoice> find(Connection connection, long sessionId, boolean lock) throws SQLException {
        try (var query = connection.prepareStatement("SELECT * FROM parking_simulation.billing_invoice WHERE session_id = ?"
                + (lock ? " FOR UPDATE" : ""))) {
            query.setLong(1, sessionId);
            try (var rows = query.executeQuery()) { return rows.next() ? Optional.of(read(rows)) : Optional.empty(); }
        }
    }

    /** Bounded read-only query for console/UI integration. */
    public List<Invoice> findByRun(Connection connection, long runId, int limit) throws SQLException {
        if (runId <= 0 || limit < 1 || limit > 1000) throw new IllegalArgumentException("Invalid run or invoice limit");
        try (var query = connection.prepareStatement("""
                SELECT * FROM parking_simulation.billing_invoice WHERE run_id = ?
                ORDER BY issued_at DESC, session_id DESC LIMIT ?
                """)) {
            query.setLong(1, runId); query.setInt(2, limit);
            try (var rows = query.executeQuery()) {
                List<Invoice> invoices = new ArrayList<>();
                while (rows.next()) invoices.add(read(rows));
                return List.copyOf(invoices);
            }
        }
    }

    void insert(Connection connection, Invoice invoice) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.billing_invoice
                    (session_id, run_id, user_id, plate, user_category, identity_verified,
                     subscription_number, subscription_valid, parked_at, left_spot_at, billable_seconds,
                     policy_id, policy_snapshot, currency, demonstration, full_weeks, tail_days, tail_hours,
                     base_amount, discount_amount, covered_amount, parking_amount, settlement_route, review_reason, issued_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            BillingContext c = invoice.context(); FeeQuote q = invoice.quote();
            insert.setLong(1, c.sessionId()); insert.setLong(2, c.runId()); insert.setString(3, c.userId());
            insert.setString(4, c.plate()); insert.setString(5, c.category().name()); insert.setBoolean(6, c.identityVerified());
            insert.setString(7, c.subscriptionNumber()); insert.setBoolean(8, c.subscriptionValid());
            insert.setLong(9, c.parkedAt()); insert.setLong(10, c.leftSpotAt()); insert.setLong(11, c.billableSeconds());
            insert.setString(12, invoice.policyId()); insert.setString(13, invoice.policySnapshot());
            insert.setString(14, invoice.currency()); insert.setBoolean(15, invoice.demonstration());
            insert.setLong(16, q.fullWeeks()); insert.setLong(17, q.tailDays()); insert.setLong(18, q.tailHours());
            insert.setBigDecimal(19, q.baseAmount()); insert.setBigDecimal(20, q.discountAmount());
            insert.setBigDecimal(21, q.subscriptionCoveredAmount()); insert.setBigDecimal(22, q.parkingAmount());
            insert.setString(23, q.settlementRoute().name()); insert.setString(24, q.reviewReason());
            insert.setLong(25, invoice.issuedAt());
            if (insert.executeUpdate() != 1) throw new SQLException("Invoice was not inserted");
        }
    }

    private static Invoice read(ResultSet rows) throws SQLException {
        try {
            BillingContext context = new BillingContext(rows.getLong("session_id"), rows.getLong("run_id"),
                    rows.getString("user_id"), rows.getString("plate"), UserType.valueOf(rows.getString("user_category")),
                    rows.getBoolean("identity_verified"), rows.getString("subscription_number"), rows.getBoolean("subscription_valid"),
                    rows.getLong("parked_at"), rows.getLong("left_spot_at"), rows.getLong("billable_seconds"));
            FeeQuote quote = new FeeQuote(rows.getLong("full_weeks"), rows.getLong("tail_days"), rows.getLong("tail_hours"),
                    rows.getBigDecimal("base_amount"), rows.getBigDecimal("discount_amount"), rows.getBigDecimal("covered_amount"),
                    rows.getBigDecimal("parking_amount"), SettlementRoute.valueOf(rows.getString("settlement_route")), rows.getString("review_reason"));
            return new Invoice(context, rows.getString("policy_id"), rows.getString("policy_snapshot"),
                    rows.getString("currency"), rows.getBoolean("demonstration"), quote, rows.getLong("issued_at"));
        } catch (IllegalArgumentException | ArithmeticException e) { throw new SQLException("Invalid persisted invoice", e); }
    }
}
