/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import static org.example.settlement.Settlement.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.example.billing.FeeQuote.SettlementRoute;

public final class AutomaticSettlement {
    public record Job(long id, long run, String kind, Long session, String user, String month, String currency,
                      String state, long dueAt, int attempts, int failures, long retrySeconds, int maximumFailures,
                      String operation, String result, String message, long updatedAt) { }
    public record Snapshot(long run, long at, AutomaticPolicy policy, List<Job> jobs) { }
    private record Clock(long run, long at, String airport) { }
    private final SettlementService.Connections connections;
    private final String airport;
    private static final String COLUMNS = "job_id,run_id,job_kind,session_id,user_id,billing_month,currency,state,due_at,attempt_no,failures,retry_seconds,maximum_failures,last_operation,last_status,message,updated_at";
    public AutomaticSettlement(SettlementService.Connections connections, String airport) {
        this.connections = Objects.requireNonNull(connections); this.airport = Objects.requireNonNull(airport);
    }
    public static boolean enabled() {
        return AirportExitIntegration.enabled()
                && Boolean.parseBoolean(System.getProperty("parking.localAutomaticSettlement", "true"));
    }

    public static void initializeRun(Connection c, long run, long at) throws SQLException, IOException {
        AutomaticPolicy p = AutomaticPolicy.defaults();
        try (var q = c.prepareStatement("""
                INSERT IGNORE INTO parking_simulation.settlement_auto_policy
                (run_id,subscription_scenario,monthly_scenario,subscription_retry_seconds,monthly_retry_seconds,maximum_failures,updated_at)
                VALUES (?,?,?,?,?,?,?)
                """)) {
            q.setLong(1, run); q.setString(2, p.subscription().name()); q.setString(3, p.monthly().name());
            q.setLong(4, p.subscriptionRetry()); q.setLong(5, p.monthlyRetry()); q.setInt(6, p.maximumFailures()); q.setLong(7, at); q.executeUpdate();
        }
        discover(c, run, at);
    }

    /** New/late monthly entries are scheduled once; a later supplemental batch reuses its job, never its receipt ID. */
    public static void discover(Connection c, long run, long at) throws SQLException {
        requireRun(c, run, at);
        record Balance(String user, String month, String currency) { }
        var groups = new ArrayList<Balance>();
        try (var q = c.prepareStatement("""
                SELECT e.user_id,e.billing_month,e.currency FROM parking_simulation.settlement_monthly_entry e
                JOIN parking_simulation.billing_invoice i ON i.session_id=e.session_id
                WHERE i.run_id=? AND e.paid_operation IS NULL
                GROUP BY e.user_id,e.billing_month,e.currency ORDER BY e.billing_month,e.user_id,e.currency
                """)) {
            q.setLong(1, run); try (var r = q.executeQuery()) { while (r.next()) groups.add(new Balance(r.getString(1), r.getString(2), r.getString(3))); }
        }
        for (Balance b : groups) {
            scheduleMonth(c, run, at, b.user(), b.month(), b.currency());
        }
        try (var q = c.prepareStatement("""
                UPDATE parking_simulation.settlement_auto_job j SET j.state='DONE',j.last_status='NOTHING_DUE',
                    j.message='Monthly balance already cleared; no new charge',j.updated_at=?
                WHERE j.run_id=? AND j.job_kind='MONTHLY' AND j.state IN ('PENDING','RETRY','REVIEW')
                  AND NOT EXISTS(SELECT 1 FROM parking_simulation.settlement_monthly_entry e
                      JOIN parking_simulation.billing_invoice i ON i.session_id=e.session_id
                      WHERE i.run_id=j.run_id AND e.user_id=j.user_id AND e.billing_month=j.billing_month
                        AND e.currency=j.currency AND e.paid_operation IS NULL)
                """)) { q.setLong(1, at); q.setLong(2, run); q.executeUpdate(); }
    }

    public static Job next(Connection c, long run) throws SQLException {
        try (var q = c.prepareStatement("SELECT " + COLUMNS + " FROM parking_simulation.settlement_auto_job WHERE run_id=? AND state IN ('PENDING','RETRY') ORDER BY due_at,job_id LIMIT 1")) {
            q.setLong(1, run); try (var r = q.executeQuery()) { return r.next() ? job(r) : null; }
        }
    }

    static void scheduleMonth(Connection c, long run, long at, String user, String month, String currency) throws SQLException {
        AutomaticPolicy p = policy(c, run); long due = Math.max(at, monthEnd(month));
        String key = "MONTH-" + hash(run + ":" + user.length() + ":" + user + ":" + month + ":" + currency);
        insert(c, key, run, "MONTHLY", null, user, month, currency, due, at, p.monthlyRetry(), p.maximumFailures());
        try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_auto_job SET state='PENDING',failures=0,due_at=?,updated_at=?,message='Supplemental monthly entries awaiting collection' WHERE job_key=? AND state='DONE'")) {
            q.setLong(1, due); q.setLong(2, at); q.setString(3, key); q.executeUpdate();
        }
    }

    static void monthlyCleared(Connection c, long run, long at, String user, String month, String currency) throws SQLException {
        try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_auto_job SET state='DONE',last_status='NOTHING_DUE',message='Monthly balance cleared; no new charge needed',updated_at=? WHERE run_id=? AND job_kind='MONTHLY' AND user_id=? AND billing_month=? AND currency=? AND state<>'DONE'")) {
            q.setLong(1, at); q.setLong(2, run); q.setString(3, user); q.setString(4, month); q.setString(5, currency); q.executeUpdate();
        }
    }

    /** Subscription parking is collected at the exit camera; immediate digital fines remain separate. */
    public static void atExit(Connection c, String airport, long run, long at, long session, String plate) throws SQLException {
        Clock clock = requireRun(c, run, at);
        if (!clock.airport().equals(airport)) throw new SQLException("Automatic exit airport mismatch");
        try (var q = c.prepareStatement("SELECT settlement_route FROM parking_simulation.billing_invoice WHERE session_id=? AND run_id=?")) {
            q.setLong(1, session); q.setLong(2, run);
            try (var r = q.executeQuery()) { if (!r.next() || !r.getString(1).equals("AUTOMATIC_DEBIT")) return; }
        }
        SettlementService service = service(airport);
        Quote quote = service.automaticQuote(c, run, at, session);
        if (!quote.plate().equals(plate)) throw new SQLException("Automatic exit plate mismatch");
        if (quote.route() != SettlementRoute.AUTOMATIC_DEBIT || quote.blocked() != null) return;
        if (quote.automaticDue().signum() == 0) {
            try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_auto_job SET state='DONE',last_status='NOTHING_DUE',message='Subscription balance already cleared; no new charge',updated_at=? WHERE run_id=? AND session_id=? AND job_kind='SUBSCRIPTION' AND state<>'DONE'")) {
                q.setLong(1, at); q.setLong(2, run); q.setLong(3, session); q.executeUpdate();
            }
            return;
        }
        AutomaticPolicy p = policy(c, run);
        insert(c, "SUB-" + session, run, "SUBSCRIPTION", session, quote.userId(), "", quote.currency(), at, at, p.subscriptionRetry(), p.maximumFailures());
        try (var q = c.prepareStatement("SELECT " + COLUMNS + " FROM parking_simulation.settlement_auto_job WHERE job_key=?")) {
            q.setString(1, "SUB-" + session);
            try (var r = q.executeQuery()) {
                if (!r.next()) throw new SQLException("Missing subscription collection job");
                Job j = job(r); if ((j.state().equals("PENDING") || j.state().equals("RETRY")) && j.dueAt() <= at) process(c, run, at, j.id());
            }
        }
    }

    public static void process(Connection c, long run, long at, long id) throws SQLException {
        Clock clock = requireRun(c, run, at);
        Job j;
        try (var q = c.prepareStatement("SELECT " + COLUMNS + " FROM parking_simulation.settlement_auto_job WHERE job_id=? AND run_id=? FOR UPDATE")) {
            q.setLong(1, id); q.setLong(2, run); try (var r = q.executeQuery()) { if (!r.next()) throw new SQLException("Automatic job not in this run"); j = job(r); }
        }
        if ((!j.state().equals("PENDING") && !j.state().equals("RETRY")) || j.dueAt() > at) return;
        AutomaticPolicy p = policy(c, run); String operation = "AUTO-" + id + "-" + (j.attempts() + 1);
        Result result = j.kind().equals("SUBSCRIPTION")
                ? service(clock.airport()).automaticSubscription(c, run, at, operation, j.session(), p.subscription().response(j.failures()))
                : service(clock.airport()).automaticMonth(c, run, at, operation, j.user(), j.month(), j.currency(), p.monthly().response(j.failures()));
        boolean done = result.status() == Status.SUCCESS || result.status() == Status.NOTHING_DUE;
        int failures = done ? 0 : j.failures() + 1;
        String state = done ? "DONE" : result.status() == Status.DENY || failures >= j.maximumFailures() ? "REVIEW" : "RETRY";
        long due = state.equals("RETRY") ? Math.addExact(at, j.retrySeconds()) : at;
        String message = result.message() + (state.equals("REVIEW") ? ". Review required before another automatic attempt." : state.equals("RETRY") ? ". Retry scheduled in virtual time." : "");
        if (message.length() > 240) message = message.substring(0, 240);
        try (var q = c.prepareStatement("""
                UPDATE parking_simulation.settlement_auto_job SET state=?,due_at=?,attempt_no=attempt_no+1,failures=?,
                    last_operation=?,last_status=?,message=?,updated_at=? WHERE job_id=? AND run_id=?
                """)) {
            q.setString(1, state); q.setLong(2, due); q.setInt(3, failures); q.setString(4, operation); q.setString(5, result.status().name());
            q.setString(6, message); q.setLong(7, at); q.setLong(8, id); q.setLong(9, run); if (q.executeUpdate() != 1) throw new SQLException("Automatic job changed");
        }
    }

    private static void insert(Connection c, String key, long run, String kind, Long session, String user, String month,
                               String currency, long due, long at, long retry, int maximum) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT IGNORE INTO parking_simulation.settlement_auto_job
                (job_key,run_id,job_kind,session_id,user_id,billing_month,currency,state,due_at,retry_seconds,maximum_failures,message,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,'PENDING',?,?,?,'Awaiting automatic collection',?,?)
                """)) {
            q.setString(1, key); q.setLong(2, run); q.setString(3, kind); q.setObject(4, session); q.setString(5, user);
            q.setString(6, month); q.setString(7, currency); q.setLong(8, due); q.setLong(9, retry); q.setInt(10, maximum); q.setLong(11, at); q.setLong(12, at); q.executeUpdate();
        }
    }

    public Snapshot snapshot() throws SQLException {
        try (var c = connections.open()) {
            c.setReadOnly(true); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            Clock clock = clock(c, false); AutomaticPolicy p = policy(c, clock.run()); var rows = new ArrayList<Job>();
            try (var q = c.prepareStatement("SELECT " + COLUMNS + " FROM parking_simulation.settlement_auto_job WHERE run_id=? ORDER BY (state='REVIEW') DESC,(state IN ('PENDING','RETRY')) DESC,updated_at DESC,job_id DESC LIMIT 100")) {
                q.setLong(1, clock.run()); try (var r = q.executeQuery()) { while (r.next()) rows.add(job(r)); }
            }
            c.commit(); return new Snapshot(clock.run(), clock.at(), p, List.copyOf(rows));
        }
    }
    public void scenarios(long expectedRun, AutomaticPolicy.Scenario subscription, AutomaticPolicy.Scenario monthly) throws SQLException {
        Objects.requireNonNull(subscription); Objects.requireNonNull(monthly);
        command(expectedRun, (c, clock) -> {
            try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_auto_policy SET subscription_scenario=?,monthly_scenario=?,updated_at=? WHERE run_id=?")) {
                q.setString(1, subscription.name()); q.setString(2, monthly.name()); q.setLong(3, clock.at()); q.setLong(4, clock.run());
                if (q.executeUpdate() != 1) throw new SQLException("Automatic policy is missing");
            }
        });
    }
    public void retry(long expectedRun, long jobId) throws SQLException {
        command(expectedRun, (c, clock) -> {
            try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_auto_job SET state='PENDING',failures=0,due_at=?,updated_at=?,message='Operator requested another automatic attempt' WHERE job_id=? AND run_id=? AND state='REVIEW'")) {
                q.setLong(1, clock.at()); q.setLong(2, clock.at()); q.setLong(3, jobId); q.setLong(4, clock.run());
                if (q.executeUpdate() != 1) throw new SQLException("Refresh: only a REVIEW job in this run can be retried");
            }
        });
    }
    @FunctionalInterface private interface Command { void run(Connection c, Clock clock) throws SQLException; }
    private void command(long expectedRun, Command work) throws SQLException {
        try (var c = connections.open()) {
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED); c.setAutoCommit(false);
            try {
                Clock clock = clock(c, true); if (clock.run() != expectedRun) throw new SQLException("Simulation run changed; refresh before acting");
                work.run(c, clock); c.commit();
            } catch (SQLException | RuntimeException error) { c.rollback(); throw error; }
        }
    }
    private Clock clock(Connection c, boolean lock) throws SQLException {
        try (var q = c.prepareStatement("SELECT run_id,virtual_at FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=? ORDER BY run_id DESC LIMIT 1" + (lock ? " FOR UPDATE" : ""))) {
            q.setString(1, airport); try (var r = q.executeQuery()) { if (!r.next()) throw new SQLException("No simulation for this airport/layout"); return new Clock(r.getLong(1), r.getLong(2), airport); }
        }
    }
    private static Clock requireRun(Connection c, long run, long at) throws SQLException {
        if (c.getAutoCommit()) throw new SQLException("Automatic collection requires an airport transaction");
        try (var q = c.prepareStatement("""
                SELECT r.virtual_at,r.airport_id FROM parking_simulation.sim_run r WHERE r.run_id=? AND r.layout_database=DATABASE()
                  AND r.run_id=(SELECT MAX(x.run_id) FROM parking_simulation.sim_run x WHERE x.layout_database=DATABASE() AND x.airport_id=r.airport_id)
                FOR UPDATE
                """)) {
            q.setLong(1, run); try (var r = q.executeQuery()) { if (!r.next() || at < r.getLong(1)) throw new SQLException("Automatic collection run/clock mismatch"); return new Clock(run, r.getLong(1), r.getString(2)); }
        }
    }
    private static AutomaticPolicy policy(Connection c, long run) throws SQLException {
        try (var q = c.prepareStatement("SELECT subscription_scenario,monthly_scenario,subscription_retry_seconds,monthly_retry_seconds,maximum_failures FROM parking_simulation.settlement_auto_policy WHERE run_id=?")) {
            q.setLong(1, run); try (var r = q.executeQuery()) {
                if (!r.next()) throw new SQLException("Start or resume the airport simulation to initialize automatic collection");
                return new AutomaticPolicy(AutomaticPolicy.Scenario.valueOf(r.getString(1)), AutomaticPolicy.Scenario.valueOf(r.getString(2)), r.getLong(3), r.getLong(4), r.getInt(5));
            }
        }
    }
    private static Job job(ResultSet r) throws SQLException {
        return new Job(r.getLong(1), r.getLong(2), r.getString(3), r.getObject(4, Long.class), r.getString(5), r.getString(6), r.getString(7),
                r.getString(8), r.getLong(9), r.getInt(10), r.getInt(11), r.getLong(12), r.getInt(13), r.getString(14), r.getString(15), r.getString(16), r.getLong(17));
    }
    private static SettlementService service(String airport) { return new SettlementService(() -> { throw new SQLException("Use the airport transaction"); }, airport, PaymentGateway.simulated()); }
    private static long monthEnd(String month) { return YearMonth.parse(month).plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond(); }
    private static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
