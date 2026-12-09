package org.example.settlement;

import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.util.*;

/** Read-only, scoped, paginated views. A failed attempted amount is never reported as collected. */
public final class SettlementQueries {
    public static final List<String> KINDS = List.of("DIGITAL", "AUTOMATIC", "MONTHLY", "GATE_REQUEST", "GATE_PASS");
    public static final List<String> STATUSES = Arrays.stream(Settlement.Status.values()).map(Enum::name).toList();
    public static final List<String> LEDGER_STATES = List.of("OPEN", "PAID", "REVIEW");
    public record Run(long id, long virtualAt) { @Override public String toString() { return "Run #" + id; } }
    public record HistoryFilter(String search, String kind, String status, LocalDate from, LocalDate through, Long run, int page, int size) {
        public HistoryFilter {
            search = clean(search); kind = option(kind, KINDS); status = option(status, STATUSES);
            if (from != null && through != null && from.isAfter(through)) throw new IllegalArgumentException("From date must be on or before through date");
            bounds(page, size);
        }
    }
    public record LedgerFilter(String search, String month, String state, Long run, int page, int size) {
        public LedgerFilter {
            search = clean(search); month = clean(month); state = option(state, LEDGER_STATES);
            if (!month.isEmpty() && (!YearMonth.parse(month).toString().equals(month) || month.length() != 7))
                throw new IllegalArgumentException("Use YYYY-MM for the billing month");
            bounds(page, size);
        }
    }
    public record Amount(String currency, BigDecimal value) { @Override public String toString() { return currency + " " + value.toPlainString(); } }
    public record Operation(String id, long run, long at, String kind, String status, BigDecimal amount, String currency,
            Long session, String user, String plate, String observedPlate, String month, String method,
            String gate, String message, String reference, Long expires) { }
    public record BatchItem(long session, String plate, String user, BigDecimal amount, String currency) { }
    public record Receipt(Operation operation, List<BatchItem> items) { }
    public record HistoryPage(List<Operation> rows, long total, long failures, List<Amount> collected) { }
    public record LedgerRow(long session, long run, String user, String plate, String category, String month,
            BigDecimal amount, String currency, long postedAt, String state, String operation, Long paidAt, String reference) { }
    public record LedgerTotal(String currency, BigDecimal accrued, BigDecimal paid, BigDecimal open, BigDecimal review) { }
    public record LedgerPage(List<LedgerRow> rows, long total, List<LedgerTotal> totals) { }

    private final SettlementService.Connections connections;
    private final String airport;
    public SettlementQueries(SettlementService.Connections connections, String airport) {
        this.connections = Objects.requireNonNull(connections); this.airport = Objects.requireNonNull(airport);
    }
    private static final String HISTORY = """
            FROM parking_simulation.settlement_operation o
            JOIN parking_simulation.settlement_operation_context x ON x.operation_id=o.operation_id
            JOIN parking_simulation.sim_run r ON r.run_id=x.run_id AND r.layout_database=x.layout_database AND r.airport_id=x.airport_id
            """;
    private static final String OP_COLUMNS = """
            o.operation_id,x.run_id,o.virtual_at,o.operation_kind,o.status,o.amount,o.currency,
            x.session_id,x.user_id,x.plate,x.observed_plate,x.billing_month,x.payment_method,x.gate_id,
            o.message,o.provider_reference,o.expires_at
            """;
    private static final String PAID = """
            po.status='SUCCESS' AND po.operation_kind='MONTHLY' AND po.currency=e.currency
            AND po.subject=e.user_id AND px.user_id=e.user_id AND px.billing_month=e.billing_month
            AND px.run_id=i.run_id AND px.layout_database=r.layout_database AND px.airport_id=r.airport_id
            AND ai.amount=e.amount AND ai.currency=e.currency
            """;
    private static final String STATE = "CASE WHEN e.paid_operation IS NULL THEN 'OPEN' WHEN " + PAID + " THEN 'PAID' ELSE 'REVIEW' END";
    private static final String LEDGER = """
            FROM parking_simulation.settlement_monthly_entry e
            JOIN parking_simulation.billing_invoice i ON i.session_id=e.session_id
            JOIN parking_simulation.sim_run r ON r.run_id=i.run_id
            LEFT JOIN parking_simulation.settlement_operation po ON po.operation_id=e.paid_operation
            LEFT JOIN parking_simulation.settlement_operation_context px ON px.operation_id=po.operation_id
            LEFT JOIN parking_simulation.settlement_monthly_attempt_item ai ON ai.operation_id=po.operation_id AND ai.session_id=e.session_id
            """;

    public List<Run> runs() throws SQLException {
        return read(c -> {
            var result = new ArrayList<Run>();
            try (var q = c.prepareStatement("SELECT run_id,virtual_at FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=? ORDER BY run_id DESC")) {
                q.setString(1, airport);
                try (var r = q.executeQuery()) { while (r.next()) result.add(new Run(r.getLong(1), r.getLong(2))); }
            }
            return List.copyOf(result);
        });
    }

    public HistoryPage history(HistoryFilter filter) throws SQLException {
        return read(c -> {
            Where w = historyWhere(filter);
            long total = scalar(c, "SELECT COUNT(*) " + HISTORY + w.sql, w.values);
            long failures = scalar(c, "SELECT COUNT(*) " + HISTORY + w.sql + " AND o.status IN ('DECLINED','ERROR','DENY')", w.values);
            var collected = new ArrayList<Amount>();
            try (var q = prepare(c, "SELECT o.currency,SUM(o.amount) " + HISTORY + w.sql
                    + " AND o.status='SUCCESS' AND o.operation_kind IN ('DIGITAL','AUTOMATIC','MONTHLY') GROUP BY o.currency ORDER BY o.currency", w.values);
                 var r = q.executeQuery()) { while (r.next()) collected.add(new Amount(r.getString(1), r.getBigDecimal(2))); }
            var rows = new ArrayList<Operation>();
            var args = pageArgs(w.values, filter.page(), filter.size());
            try (var q = prepare(c, "SELECT " + OP_COLUMNS + HISTORY + w.sql + " ORDER BY o.virtual_at DESC,x.sequence_no DESC LIMIT ? OFFSET ?", args);
                 var r = q.executeQuery()) { while (r.next()) rows.add(operation(r)); }
            return new HistoryPage(List.copyOf(rows), total, failures, List.copyOf(collected));
        });
    }

    public Optional<Receipt> receipt(String id) throws SQLException {
        return read(c -> {
            Operation operation;
            try (var q = prepare(c, "SELECT " + OP_COLUMNS + HISTORY
                    + " WHERE x.layout_database=DATABASE() AND x.airport_id=? AND o.operation_id=?", List.of(airport, id));
                 var r = q.executeQuery()) {
                if (!r.next()) return Optional.empty(); operation = operation(r);
            }
            var items = new ArrayList<BatchItem>();
            try (var q = prepare(c, """
                    SELECT a.session_id,i.plate,i.user_id,a.amount,a.currency
                    FROM parking_simulation.settlement_monthly_attempt_item a
                    JOIN parking_simulation.billing_invoice i ON i.session_id=a.session_id
                    WHERE a.operation_id=? AND i.run_id=? ORDER BY a.session_id
                    """, List.of(id, operation.run())); var r = q.executeQuery()) {
                while (r.next()) items.add(new BatchItem(r.getLong(1), r.getString(2), r.getString(3), r.getBigDecimal(4), r.getString(5)));
            }
            return Optional.of(new Receipt(operation, List.copyOf(items)));
        });
    }

    public LedgerPage ledger(LedgerFilter filter) throws SQLException {
        return read(c -> {
            Where w = ledgerWhere(filter);
            long total = scalar(c, "SELECT COUNT(*) " + LEDGER + w.sql, w.values);
            var totals = new ArrayList<LedgerTotal>();
            try (var q = prepare(c, "SELECT e.currency,SUM(e.amount),"
                    + "SUM(CASE WHEN (" + STATE + ")='PAID' THEN e.amount ELSE 0 END),"
                    + "SUM(CASE WHEN (" + STATE + ")='OPEN' THEN e.amount ELSE 0 END),"
                    + "SUM(CASE WHEN (" + STATE + ")='REVIEW' THEN e.amount ELSE 0 END) "
                    + LEDGER + w.sql + " GROUP BY e.currency ORDER BY e.currency", w.values); var r = q.executeQuery()) {
                while (r.next()) totals.add(new LedgerTotal(r.getString(1), r.getBigDecimal(2), r.getBigDecimal(3), r.getBigDecimal(4), r.getBigDecimal(5)));
            }
            var rows = new ArrayList<LedgerRow>();
            try (var q = prepare(c, "SELECT e.session_id,i.run_id,e.user_id,i.plate,i.user_category,e.billing_month,e.amount,e.currency,e.posted_at,"
                    + STATE + ",e.paid_operation,po.virtual_at,po.provider_reference " + LEDGER + w.sql
                    + " ORDER BY e.billing_month DESC,e.posted_at DESC,e.session_id DESC LIMIT ? OFFSET ?", pageArgs(w.values, filter.page(), filter.size()));
                 var r = q.executeQuery()) {
                while (r.next()) rows.add(new LedgerRow(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6),
                        r.getBigDecimal(7), r.getString(8), r.getLong(9), r.getString(10), r.getString(11), r.getObject(12, Long.class), r.getString(13)));
            }
            return new LedgerPage(List.copyOf(rows), total, List.copyOf(totals));
        });
    }

    private Where historyWhere(HistoryFilter f) {
        var w = new Where(" WHERE x.layout_database=DATABASE() AND x.airport_id=?", airport);
        if (f.run() != null) w.add("x.run_id=?", f.run());
        if (!f.kind().isEmpty()) w.add("o.operation_kind=?", f.kind());
        if (!f.status().isEmpty()) w.add("o.status=?", f.status());
        if (f.from() != null) w.add("o.virtual_at>=?", f.from().atStartOfDay(ZoneOffset.UTC).toEpochSecond());
        if (f.through() != null) w.add("o.virtual_at<?", f.through().plusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond());
        if (!f.search().isEmpty()) {
            String batch = "EXISTS (SELECT 1 FROM parking_simulation.settlement_monthly_attempt_item a "
                    + "JOIN parking_simulation.billing_invoice bi ON bi.session_id=a.session_id "
                    + "WHERE a.operation_id=o.operation_id AND bi.run_id=x.run_id AND ";
            if (f.search().startsWith("#")) {
                long id = invoiceId(f.search());
                w.sql += " AND (x.session_id=? OR " + batch + "a.session_id=?))";
                w.values.add(id); w.values.add(id);
            } else {
                String pattern = pattern(f.search());
                w.sql += " AND (UPPER(x.plate) LIKE ? ESCAPE '!' OR UPPER(x.user_id) LIKE ? ESCAPE '!'"
                        + " OR UPPER(o.operation_id) LIKE ? ESCAPE '!' OR UPPER(o.provider_reference) LIKE ? ESCAPE '!'"
                        + " OR UPPER(x.observed_plate) LIKE ? ESCAPE '!' OR " + batch
                        + "(UPPER(bi.plate) LIKE ? ESCAPE '!' OR UPPER(bi.user_id) LIKE ? ESCAPE '!')))";
                for (int i = 0; i < 7; i++) w.values.add(pattern);
            }
        }
        return w;
    }
    private Where ledgerWhere(LedgerFilter f) {
        var w = new Where(" WHERE r.layout_database=DATABASE() AND r.airport_id=?", airport);
        if (f.run() != null) w.add("i.run_id=?", f.run());
        if (!f.month().isEmpty()) w.add("e.billing_month=?", f.month());
        if (!f.state().isEmpty()) w.add("(" + STATE + ")=?", f.state());
        search(w, f.search(), "e.session_id", "i.plate", "e.user_id");
        return w;
    }
    private static void search(Where w, String value, String idColumn, String... columns) {
        if (value.isEmpty()) return;
        if (value.startsWith("#")) {
            w.add(idColumn + "=?", invoiceId(value));
            return;
        }
        String pattern = pattern(value);
        var parts = new ArrayList<String>();
        for (String column : columns) { parts.add("UPPER(" + column + ") LIKE ? ESCAPE '!'"); w.values.add(pattern); }
        w.sql += " AND (" + String.join(" OR ", parts) + ")";
    }
    private static long invoiceId(String value) {
        try { long id = Long.parseLong(value.substring(1)); if (id < 1) throw new NumberFormatException(); return id; }
        catch (NumberFormatException error) { throw new IllegalArgumentException("Use # followed by an invoice number, for example #12"); }
    }
    private static String pattern(String value) {
        return "%" + value.toUpperCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }
    private static Operation operation(ResultSet r) throws SQLException {
        return new Operation(r.getString(1), r.getLong(2), r.getLong(3), r.getString(4), r.getString(5), r.getBigDecimal(6), r.getString(7),
                r.getObject(8, Long.class), r.getString(9), r.getString(10), r.getString(11), r.getString(12), r.getString(13), r.getString(14),
                r.getString(15), r.getString(16), r.getObject(17, Long.class));
    }
    private static PreparedStatement prepare(Connection c, String sql, List<?> values) throws SQLException {
        var q = c.prepareStatement(sql);
        try { for (int i = 0; i < values.size(); i++) q.setObject(i + 1, values.get(i)); return q; }
        catch (SQLException error) { q.close(); throw error; }
    }
    private static long scalar(Connection c, String sql, List<?> values) throws SQLException {
        try (var q = prepare(c, sql, values); var r = q.executeQuery()) { r.next(); return r.getLong(1); }
    }
    private static List<Object> pageArgs(List<?> args, int page, int size) {
        var values = new ArrayList<Object>(args); values.add(size); values.add((long) page * size); return values;
    }
    private <T> T read(Read<T> action) throws SQLException {
        try (var c = connections.open()) {
            c.setReadOnly(true); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            try { T result = action.run(c); c.commit(); return result; }
            catch (SQLException | RuntimeException error) { try { c.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); } throw error; }
        }
    }
    @FunctionalInterface private interface Read<T> { T run(Connection c) throws SQLException; }
    private static final class Where {
        String sql; final List<Object> values = new ArrayList<>();
        Where(String sql, Object value) { this.sql = sql; values.add(value); }
        void add(String sql, Object value) { this.sql += " AND " + sql; values.add(value); }
    }
    private static String clean(String value) { return value == null ? "" : value.strip(); }
    private static String option(String value, List<String> allowed) {
        value = clean(value); if (!value.isEmpty() && !allowed.contains(value)) throw new IllegalArgumentException("Invalid filter: " + value); return value;
    }
    private static void bounds(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Page must be non-negative and page size must be 1–100");
    }
}
