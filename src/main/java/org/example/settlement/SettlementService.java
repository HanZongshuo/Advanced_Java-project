/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import static org.example.settlement.Settlement.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.example.billing.BillingRepository;
import org.example.billing.FeeQuote.SettlementRoute;
import org.example.billing.Invoice;

public class SettlementService {
    @FunctionalInterface public interface Connections { Connection open() throws SQLException; }
    private final Connections connections;
    private final String airport;
    private final PaymentGateway gateway;
    private final long permitSeconds;

    public SettlementService(Connections connections, String airport, PaymentGateway gateway) {
        this(connections, airport, gateway, 60);
    }
    public SettlementService(Connections connections, String airport, PaymentGateway gateway, long permitSeconds) {
        this.connections = Objects.requireNonNull(connections);
        this.airport = text(airport, 191);
        this.gateway = Objects.requireNonNull(gateway);
        if (permitSeconds < 1 || permitSeconds > 3600) throw new IllegalArgumentException("Permit duration must be 1–3600 seconds");
        this.permitSeconds = permitSeconds;
    }

    protected final SettlementService usingGateway(PaymentGateway replacement) {
        return new SettlementService(connections,airport,replacement,permitSeconds);
    }

    public List<Row> list() throws SQLException {
        try (var c = connections.open()) {
            c.setReadOnly(true);
            try (var q = c.prepareStatement("""
                    SELECT s.session_id,s.plate,s.user_category,s.state FROM parking_simulation.sim_session s
                    JOIN parking_simulation.billing_invoice i ON i.session_id=s.session_id
                    JOIN parking_simulation.sim_run r ON r.run_id=s.run_id
                    WHERE r.layout_database=DATABASE() AND r.airport_id=?
                      AND r.run_id=(SELECT MAX(run_id) FROM parking_simulation.sim_run
                                   WHERE layout_database=DATABASE() AND airport_id=?)
                    ORDER BY i.issued_at DESC,s.session_id DESC LIMIT 200
                    """)) {
                q.setString(1, airport); q.setString(2, airport);
                var result = new ArrayList<Row>();
                try (var rows = q.executeQuery()) {
                    while (rows.next()) result.add(new Row(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getString(4)));
                }
                return List.copyOf(result);
            }
        }
    }

    public Quote quote(long session) throws SQLException {
        try (var c = connections.open()) {
            c.setReadOnly(true); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            try {
                Clock clock = clock(c, false);
                Quote quote = assess(c, account(c, session, clock, false), clock.at());
                c.commit(); return quote;
            } catch (Denied denied) { throw new SQLException(denied.getMessage()); }
        }
    }

    public Result payDigital(String key, long session, BigDecimal expected, Method method) throws SQLException {
        BigDecimal amount = money(expected);
        if (method == null || method == Method.AUTOMATIC_DEBIT) throw new IllegalArgumentException("Choose a digital payment method");

        return execute(key, "DIGITAL", session, "", session + "|" + amount + "|" + method,
                new SettlementAudit.Request(method.name(), null, null, null, null), (c, clock) -> {
            var quote = assess(c, account(c, session, clock, true), clock.at());
            requireActionable(quote);
            return charge(key, amount, quote.digitalDue(), quote.currency(), method);
        });
    }

    public Result debitSubscription(String key, long session, BigDecimal expected) throws SQLException {
        BigDecimal amount = money(expected);
        return execute(key, "AUTOMATIC", session, "", session + "|" + amount,
                new SettlementAudit.Request(Method.AUTOMATIC_DEBIT.name(), null, null, null, null), (c, clock) -> {
            var quote = assess(c, account(c, session, clock, true), clock.at());
            requireActionable(quote);
            if (quote.route() != SettlementRoute.AUTOMATIC_DEBIT) throw new Denied("This invoice does not use automatic debit");
            return charge(key, amount, quote.automaticDue(), quote.currency(), Method.AUTOMATIC_DEBIT);
        });
    }

    /** Staff parking becomes a receivable at the gate. Fines still require immediate digital payment. */
    public Result requestExit(String key, long session, String plate, String gate) throws SQLException {
        String observed = text(plate, 24), gateId = text(gate, 40);
        return execute(key, "GATE_REQUEST", session, "", session + "|" + observed + "|" + gateId,
                new SettlementAudit.Request(null, null, observed, gateId, null),
                (c, clock) -> authorize(c, clock, key, session, observed, gateId));
    }

    public Result confirmPassage(String key, String permit, String plate, String gate) throws SQLException {
        String permitId = text(permit, 80), observed = text(plate, 24), gateId = text(gate, 40);
        return execute(key, "GATE_PASS", null, "", permitId + "|" + observed + "|" + gateId,
                new SettlementAudit.Request(null, null, observed, gateId, permitId),
                (c, clock) -> passage(c, clock, key, permitId, observed, gateId));
    }

    @FunctionalInterface
    interface GateRelease { void release() throws SQLException; }

    /** Joins the airport event transaction. The caller commits passage, source EXIT and event together. */
    Result completeAirportExit(Connection c, long run, long at, long session, String plate, String gate,
            GateRelease release) throws SQLException {
        if (c.getAutoCommit()) throw new SQLException("Airport exit requires an explicit event transaction");
        Clock current = clock(c, true);
        if (current.run() != run || at < current.at()) throw new SQLException("Airport exit run or clock mismatch");
        Clock eventClock = new Clock(run, at);
        String observed = text(plate, 24), gateId = text(gate, 40);
        String request = "AIRPORT-REQUEST-" + session + "-" + at;
        Result permission = perform(c, request, "GATE_REQUEST", session, "", session + "|" + observed + "|" + gateId,
                new SettlementAudit.Request(null, null, observed, gateId, null), eventClock,
                (connection, clock) -> authorize(connection, clock, request, session, observed, gateId));
        if (permission.status() != Status.ALLOW) return permission;
        release.release();
        String pass = "AIRPORT-PASS-" + session + "-" + at;
        return perform(c, pass, "GATE_PASS", null, "", request + "|" + observed + "|" + gateId,
                new SettlementAudit.Request(null, null, observed, gateId, request), eventClock,
                (connection, clock) -> passage(connection, clock, pass, request, observed, gateId));
    }

    private Result authorize(Connection c, Clock clock, String key, long session, String observed, String gateId) throws SQLException, Denied {
        Account account = account(c, session, clock, true);
        if (!account.plate().equals(observed)) throw new Denied("Plate does not match this parking session");
        Quote quote = assess(c, account, clock.at()); requireActionable(quote);
        if (quote.route() == SettlementRoute.MONTHLY_ACCOUNT && !quote.monthlyPosted()) {
            postMonthly(c, account.invoice(), clock.at());
            quote = assess(c, account, clock.at());
        }
        requireCleared(quote);
        long expires = Math.addExact(clock.at(), permitSeconds);
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_gate_permit
                (permit_id,session_id,plate,gate_id,issued_at,expires_at) VALUES (?,?,?,?,?,?)
                """)) {
            q.setString(1, key); q.setLong(2, session); q.setString(3, observed); q.setString(4, gateId);
            q.setLong(5, clock.at()); q.setLong(6, expires); q.executeUpdate();
        }
        return new Result(key, Status.ALLOW, ZERO, quote.currency(), "Exit authorized for this plate and gate", key, expires);
    }

    private Result passage(Connection c, Clock clock, String key, String permitId, String observed, String gateId) throws SQLException, Denied {
        long session, expires;
        try (var q = c.prepareStatement("SELECT session_id,plate,gate_id,expires_at FROM parking_simulation.settlement_gate_permit WHERE permit_id=?")) {
            q.setString(1, permitId);
            try (var rows = q.executeQuery()) {
                if (!rows.next()) throw new Denied("Unknown gate permit");
                session = rows.getLong(1); expires = rows.getLong(4);
                if (!rows.getString(2).equals(observed) || !rows.getString(3).equals(gateId)) throw new Denied("Permit is for a different plate or gate");
            }
        }
        Quote quote = assess(c, account(c, session, clock, true), clock.at());
        requireActionable(quote);
        if (clock.at() >= expires) throw new Denied("Permit expired; request a new exit authorization");
        requireCleared(quote);
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_exit (session_id,permit_id,plate,gate_id,passed_at)
                VALUES (?,?,?,?,?)
                """)) {
            q.setLong(1, session); q.setString(2, permitId); q.setString(3, observed); q.setString(4, gateId);
            q.setLong(5, clock.at()); q.executeUpdate();
        }
        return new Result(key, Status.PASSED, ZERO, quote.currency(), "Passage confirmed; barrier closed", permitId, null);
    }

    /** Processes only the selected airport/run, customer, currency and completed UTC month. */
    public Result debitMonth(String key, String user, String month, String currency) throws SQLException {
        String userId = text(user, 32), iso = text(currency, 3);
        if (!iso.matches("[A-Z]{3}")) throw new IllegalArgumentException("Use an ISO currency code");
        YearMonth period = YearMonth.parse(month);
        if (!period.toString().equals(month)) throw new IllegalArgumentException("Use YYYY-MM");
        return execute(key, "MONTHLY", null, userId, userId + "|" + month + "|" + iso,
                new SettlementAudit.Request(Method.AUTOMATIC_DEBIT.name(), month, null, null, null),
                (c, clock) -> collectMonth(c, clock, key, userId, month, iso));
    }

    Quote automaticQuote(Connection c, long run, long at, long session) throws SQLException {
        Clock event = automaticClock(c, run, at);
        try { return assess(c, account(c, session, event, true), at); }
        catch (Denied denied) { throw new SQLException(denied.getMessage()); }
    }

    Result automaticSubscription(Connection c, long run, long at, String key, long session) throws SQLException {
        Clock event = automaticClock(c, run, at);
        return perform(c, key, "AUTOMATIC", session, "", "AUTO|" + session,
                new SettlementAudit.Request(Method.AUTOMATIC_DEBIT.name(), null, null, null, null), event, (connection, clock) -> {
                    Quote quote = assess(connection, account(connection, session, clock, true), clock.at());
                    requireActionable(quote);
                    if (quote.route() != SettlementRoute.AUTOMATIC_DEBIT) throw new Denied("This invoice does not use subscription debit");
                    return charge(key, quote.automaticDue(), quote.automaticDue(), quote.currency(), Method.AUTOMATIC_DEBIT);
                });
    }

    Result automaticMonth(Connection c, long run, long at, String key, String user, String month, String currency) throws SQLException {
        Clock event = automaticClock(c, run, at);
        return perform(c, key, "MONTHLY", null, user, "AUTO|" + user + "|" + month + "|" + currency,
                new SettlementAudit.Request(Method.AUTOMATIC_DEBIT.name(), month, null, null, null), event,
                (connection, clock) -> collectMonth(connection, clock, key, user, month, currency));
    }

    private Clock automaticClock(Connection c, long run, long at) throws SQLException {
        if (c.getAutoCommit()) throw new SQLException("Automatic collection must join an event transaction");
        Clock clock = clock(c, true);
        if (clock.run() != run || at < clock.at()) throw new SQLException("Automatic collection clock/scope mismatch");
        return new Clock(run, at);
    }

    private Result collectMonth(Connection c, Clock clock, String key, String userId, String month, String iso) throws SQLException, Denied {
            if (!YearMonth.parse(month).isBefore(month(clock.at()))) throw new Denied("This month has not ended in virtual UTC time");
            monthlyLock(c, userId, month, iso);
            var sessions = new ArrayList<Long>(); BigDecimal total = ZERO;
            try (var q = c.prepareStatement("""
                    SELECT e.session_id,e.amount,i.parking_amount,i.currency,i.user_id,i.identity_verified,
                           i.settlement_route,i.left_spot_at,i.review_reason FROM parking_simulation.settlement_monthly_entry e
                    JOIN parking_simulation.billing_invoice i ON i.session_id=e.session_id
                    WHERE i.run_id=? AND e.user_id=? AND e.billing_month=? AND e.currency=? AND e.paid_operation IS NULL
                    ORDER BY e.session_id FOR UPDATE
                    """)) {
                q.setLong(1, clock.run()); q.setString(2, userId); q.setString(3, month); q.setString(4, iso);
                try (var rows = q.executeQuery()) {
                    while (rows.next()) {
                        if (rows.getBigDecimal(3) == null || rows.getBigDecimal(2).compareTo(rows.getBigDecimal(3)) != 0
                                || !iso.equals(rows.getString(4)) || !userId.equals(rows.getString(5)) || !rows.getBoolean(6)
                                || !rows.getString(7).equals("MONTHLY_ACCOUNT") || !month(rows.getLong(8)).toString().equals(month)
                                || rows.getString(9) != null)
                            throw new Denied("Monthly entry differs from its issued invoice; reconciliation required");
                        sessions.add(rows.getLong(1)); total = total.add(rows.getBigDecimal(2));
                        SettlementAudit.item(c, key, rows.getLong(1), rows.getBigDecimal(2), iso);
                    }
                }
            }
            Result result = charge(key, total, total, iso, Method.AUTOMATIC_DEBIT);
            if (result.status() == Status.SUCCESS) {
                try (var q = c.prepareStatement("UPDATE parking_simulation.settlement_monthly_entry SET paid_operation=? WHERE session_id=? AND paid_operation IS NULL")) {
                    for (long session : sessions) { q.setString(1, key); q.setLong(2, session); if (q.executeUpdate() != 1) throw new SQLException("Monthly entry changed"); }
                }
                if (AutomaticSettlement.enabled()) AutomaticSettlement.monthlyCleared(c, clock.run(), clock.at(), userId, month, iso);
            }
            return result;
    }

    private Result charge(String key, BigDecimal expected, BigDecimal due, String currency, Method method) throws Denied {
        if (due.signum() == 0) return new Result(key, Status.NOTHING_DUE, ZERO, currency, "No outstanding amount; no new charge", null, null);
        if (expected.compareTo(due) != 0) throw new Denied("Balance changed; refresh before paying");
        var answer = gateway.charge(new PaymentGateway.Request(key, due, currency, method));
        if (answer == null || (answer.status() != Status.SUCCESS && answer.status() != Status.DECLINED && answer.status() != Status.ERROR)
                || (answer.status() == Status.SUCCESS && (answer.reference() == null || answer.reference().isBlank())))
            throw new IllegalStateException("Invalid payment gateway response");
        return new Result(key, answer.status(), due, currency, answer.message(), answer.reference(), null);
    }

    private Account account(Connection c, long session, Clock clock, boolean lock) throws SQLException, Denied {
        long run, arrival; String plate, state, user;
        try (var q = c.prepareStatement("SELECT run_id,arrival_number,plate,state,user_id FROM parking_simulation.sim_session WHERE session_id=?" + (lock ? " FOR UPDATE" : ""))) {
            q.setLong(1, session);
            try (var rows = q.executeQuery()) {
                if (!rows.next()) throw new Denied("Unknown parking session");
                run = rows.getLong(1); arrival = rows.getLong(2); plate = rows.getString(3); state = rows.getString(4); user = rows.getString(5);
            }
        }
        if (run != clock.run()) throw new Denied("Session belongs to another airport or a historical run");
        Invoice invoice = new BillingRepository().find(c, session).orElseThrow(() -> new Denied("No issued parking invoice; exit blocked"));
        if (invoice.context().runId() != run || !invoice.context().plate().equals(plate) || !invoice.context().userId().equals(user))
            throw new Denied("Invoice and parking session do not match");
        if (clock.at() < invoice.issuedAt()) throw new Denied("Invoice is ahead of the current virtual clock");
        var fines = new ArrayList<Fine>(); String mismatch = null;
        try (var q = c.prepareStatement("""
                SELECT violation_id,violation_type,penalty_amount,currency,resolved_at FROM parking_simulation.sim_violation
                WHERE run_id=? AND arrival_number=? AND detected_at<=? ORDER BY violation_id
                """ + (lock ? " FOR UPDATE" : ""))) {
            q.setLong(1, run); q.setLong(2, arrival); q.setLong(3, clock.at());
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    BigDecimal recorded = money(rows.getBigDecimal(3));
                    Long resolved = rows.getObject(5, Long.class);
                    boolean waived = rows.getString(2).equals("UNAUTHORIZED_PARKING") && resolved != null && resolved <= clock.at();
                    if (!invoice.currency().equals(rows.getString(4)) && !waived) mismatch = "Parking fee and fines use different currencies; review required";
                    fines.add(new Fine(rows.getLong(1), rows.getString(2), recorded, waived ? ZERO : recorded, waived));
                }
            }
        }
        if(org.example.security.AccessibilitySchema.enabled()){
            try(var q=c.prepareStatement("SELECT penalty_id,amount,currency FROM parking_simulation.accessibility_penalty WHERE run_id=? AND session_id=? AND confirmed_at<=? ORDER BY penalty_id")){
                q.setLong(1,run);q.setLong(2,session);q.setLong(3,clock.at());
                try(var rows=q.executeQuery()){while(rows.next()){
                    BigDecimal amount=money(rows.getBigDecimal(2));
                    if(!invoice.currency().equals(rows.getString(3)))mismatch="Accessibility fine and parking fee use different currencies; review required";
                    fines.add(new Fine(rows.getLong(1),"ACCESSIBILITY_UNAUTHORIZED",amount,amount,false));
                }}
            }
            if(org.example.security.AccessibilityService.pendingReview(c,run,session))mismatch="Accessibility inspection is pending control-center review";
        }
        return new Account(invoice, arrival, plate, state, fines, mismatch);
    }

    private Quote assess(Connection c, Account account, long at) throws SQLException {
        Invoice invoice = account.invoice(); long session = invoice.context().sessionId();
        BigDecimal digital = ZERO, automatic = ZERO;
        try (var q = c.prepareStatement("""
                SELECT operation_kind,COALESCE(SUM(amount),0) FROM parking_simulation.settlement_operation
                WHERE session_id=? AND status='SUCCESS' AND operation_kind IN ('DIGITAL','AUTOMATIC') GROUP BY operation_kind
                """)) {
            q.setLong(1, session);
            try (var rows = q.executeQuery()) { while (rows.next()) { if (rows.getString(1).equals("DIGITAL")) digital = rows.getBigDecimal(2); else automatic = rows.getBigDecimal(2); } }
        }
        BigDecimal fineTotal = account.fines().stream().map(Fine::payable).reduce(ZERO, BigDecimal::add);
        BigDecimal parking = invoice.quote().parkingAmount();
        String blocked = account.mismatch();
        if (parking == null || invoice.quote().requiresReview()) blocked = "Parking fee requires manual review";
        else parking = money(parking);
        if (!invoice.context().identityVerified()) blocked = "Identity has not been verified";
        if (!account.state().equals("LEFT_SPOT")) blocked = account.state().equals("EXITED")
                ? "Legacy simulator already recorded exit; this module cannot authorize it again" : "Vehicle has not left its space";
        boolean posted = parking != null && parking.signum() == 0, monthlyPaid = posted;
        try (var q = c.prepareStatement("SELECT amount,currency,user_id,billing_month,paid_operation FROM parking_simulation.settlement_monthly_entry WHERE session_id=?")) {
            q.setLong(1, session);
            try (var rows = q.executeQuery()) {
                if (rows.next()) {
                    posted = true; monthlyPaid = rows.getString(5) != null;
                    if (parking == null || rows.getBigDecimal(1).compareTo(parking) != 0 || !rows.getString(2).equals(invoice.currency())
                            || !rows.getString(3).equals(invoice.context().userId()) || !rows.getString(4).equals(month(invoice.context().leftSpotAt()).toString()))
                        blocked = "Monthly ledger differs from the invoice; reconciliation required";
                }
            }
        }
        boolean passed;
        try (var q = c.prepareStatement("SELECT 1 FROM parking_simulation.settlement_exit WHERE session_id=?")) {
            q.setLong(1, session); try (var rows = q.executeQuery()) { passed = rows.next(); }
        }
        if (passed) blocked = "Passage has already been recorded in this gate module";
        BigDecimal digitalTarget = fineTotal, autoTarget = ZERO;
        if (parking != null) {
            if (invoice.quote().settlementRoute() == SettlementRoute.DIGITAL_PAYMENT) digitalTarget = digitalTarget.add(parking);
            if (invoice.quote().settlementRoute() == SettlementRoute.AUTOMATIC_DEBIT) autoTarget = parking;
            if (invoice.quote().settlementRoute() == SettlementRoute.SUBSCRIPTION_COVERED && parking.signum() != 0) blocked = "Invalid subscription coverage invoice";
        }
        if (digital.compareTo(digitalTarget) > 0 || automatic.compareTo(autoTarget) > 0) blocked = "Payments exceed current charges; reconciliation required";
        return new Quote(session, account.plate(), invoice.context().userId(), invoice.context().category().name(), account.state(),
                invoice.currency(), invoice.quote().settlementRoute(), parking, fineTotal, digital, automatic,
                digitalTarget.subtract(digital).max(ZERO), autoTarget.subtract(automatic).max(ZERO), posted, monthlyPaid, passed,
                blocked, account.fines(), month(invoice.context().leftSpotAt()).toString(), at);
    }

    private void postMonthly(Connection c, Invoice invoice, long at) throws SQLException {
        var context = invoice.context(); String month = month(context.leftSpotAt()).toString();
        monthlyLock(c, context.userId(), month, invoice.currency());
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_monthly_entry
                (session_id,user_id,billing_month,currency,amount,posted_at) VALUES (?,?,?,?,?,?)
                """)) {
            q.setLong(1, context.sessionId()); q.setString(2, context.userId()); q.setString(3, month);
            q.setString(4, invoice.currency()); q.setBigDecimal(5, invoice.quote().parkingAmount()); q.setLong(6, at); q.executeUpdate();
        }
        if (AutomaticSettlement.enabled()) AutomaticSettlement.scheduleMonth(c, context.runId(), at, context.userId(), month, invoice.currency());
    }

    private static void monthlyLock(Connection c, String user, String month, String currency) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_monthly_account (user_id,billing_month,currency) VALUES (?,?,?)
                ON DUPLICATE KEY UPDATE user_id=user_id
                """)) { q.setString(1, user); q.setString(2, month); q.setString(3, currency); q.executeUpdate(); }
    }

    private static void requireActionable(Quote quote) throws Denied { if (quote.blocked() != null) throw new Denied(quote.blocked()); }
    private static void requireCleared(Quote quote) throws Denied {
        requireActionable(quote);
        if (quote.digitalDue().signum() > 0) throw new Denied("Digital payment is still due (parking and/or fines)");
        if (quote.automaticDue().signum() > 0) throw new Denied("Subscription debit has not succeeded");
        if (quote.route() == SettlementRoute.MONTHLY_ACCOUNT && !quote.monthlyPosted()) throw new Denied("Staff parking has not been posted to the monthly account");
    }

    private Clock clock(Connection c, boolean lock) throws SQLException {
        try (var q = c.prepareStatement("SELECT run_id,virtual_at FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=? ORDER BY run_id DESC LIMIT 1" + (lock ? " FOR UPDATE" : ""))) {
            q.setString(1, airport);
            try (var rows = q.executeQuery()) { if (!rows.next()) throw new SQLException("No simulation run for this airport/database"); return new Clock(rows.getLong(1), rows.getLong(2)); }
        }
    }

    private Result execute(String key, String kind, Long session, String subject, String payload, SettlementAudit.Request audit, Action work) throws SQLException {
        // InnoDB can choose a victim when a legacy event and a settlement acquire locks in opposite order.
        // All bundled provider effects are simulated inside this transaction, so a full retry is safe.
        for (int attempt = 0; ; attempt++) {
            try { return transaction(key, kind, session, subject, payload, audit, work); }
            catch (SQLException error) {
                if (attempt >= 4 || (!"40001".equals(error.getSQLState()) && error.getErrorCode() != 1213)) throw error;
                try { Thread.sleep(java.util.concurrent.ThreadLocalRandom.current().nextLong(10, 51)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new SQLException("Settlement retry interrupted", interrupted); }
            }
        }
    }

    private Result transaction(String key, String kind, Long session, String subject, String payload, SettlementAudit.Request audit, Action work) throws SQLException {
        try (var c = connections.open()) {
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED); c.setAutoCommit(false);
            try {
                Result result = perform(c, key, kind, session, subject, payload, audit, null, work);
                c.commit(); return result;
            } catch (SQLException | RuntimeException error) {
                try { c.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
                throw error;
            }
        }
    }

    private Result perform(Connection c, String key, String kind, Long session, String subject, String payload,
            SettlementAudit.Request audit, Clock eventClock, Action work) throws SQLException {
        text(key, 80);
        try (var q = c.prepareStatement("INSERT INTO parking_simulation.settlement_lock (lock_key) VALUES (?) ON DUPLICATE KEY UPDATE lock_key=lock_key")) {
            q.setString(1, key); q.executeUpdate();
        }
        String fingerprint = digest(c.getCatalog() + "|" + airport + "|" + kind + "|" + payload);
        // The dedicated key row already serializes this ID; a missing-operation gap lock would deadlock other IDs.
        try (var q = c.prepareStatement("SELECT * FROM parking_simulation.settlement_operation WHERE operation_id=?")) {
            q.setString(1, key);
            try (var rows = q.executeQuery()) {
                if (rows.next()) {
                    if (!rows.getString("payload_hash").equals(fingerprint)
                            && !(java.util.Set.of("DIGITAL","AUTOMATIC","MONTHLY").contains(kind)
                                && org.example.persistence.LegacyDemoFingerprints.payment(c.getCatalog()+"|"+airport+"|"+kind+"|"+payload+"|",rows.getString("payload_hash"))))
                        throw new SQLException("Operation ID was already used for different request data");
                    var result = new Result(key, Status.valueOf(rows.getString("status")), rows.getBigDecimal("amount"), rows.getString("currency"),
                            rows.getString("message"), rows.getString("provider_reference"), rows.getObject("expires_at", Long.class));
                    return result;
                }
            }
        }
        // A current locking read serializes different request IDs before any snapshot reads.
        // Original events also update this row before commit, keeping amounts and virtual time aligned.
        Clock clock = eventClock == null ? clock(c, true) : eventClock;
        try (var q = c.prepareStatement("""
                INSERT INTO parking_simulation.settlement_operation
                (operation_id,payload_hash,operation_kind,session_id,subject,virtual_at,status,message)
                VALUES (?,?,?,?,?,?,'PENDING','')
                """)) {
            q.setString(1, key); q.setString(2, fingerprint); q.setString(3, kind); q.setObject(4, session);
            q.setString(5, subject); q.setLong(6, clock.at()); q.executeUpdate();
        }
        SettlementAudit.record(c, key, airport, clock.run(), clock.at(), session, subject, audit);
        Result result;
        try { result = work.run(c, clock); }
        catch (Denied denied) { result = new Result(key, Status.DENY, null, null, denied.getMessage(), null, null); }
        try (var q = c.prepareStatement("""
                UPDATE parking_simulation.settlement_operation SET status=?,amount=?,currency=?,message=?,provider_reference=?,expires_at=?
                WHERE operation_id=? AND status='PENDING'
                """)) {
            q.setString(1, result.status().name()); q.setBigDecimal(2, result.amount()); q.setString(3, result.currency());
            q.setString(4, result.message()); q.setString(5, result.reference()); q.setObject(6, result.expiresAt()); q.setString(7, key);
            if (q.executeUpdate() != 1) throw new SQLException("Settlement operation could not be completed");
        }
        return result;
    }

    private static String digest(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    private static String text(String input, int limit) {
        if (input == null || input.isBlank() || input.length() > limit || !input.equals(input.strip())) throw new IllegalArgumentException("Invalid identifier");
        return input;
    }
    private static YearMonth month(long at) { return YearMonth.from(Instant.ofEpochSecond(at).atZone(ZoneOffset.UTC)); }
    private record Clock(long run, long at) { }
    private record Account(Invoice invoice, long arrival, String plate, String state, List<Fine> fines, String mismatch) { }
    @FunctionalInterface private interface Action { Result run(Connection c, Clock clock) throws SQLException, Denied; }
    private static final class Denied extends Exception { Denied(String message) { super(message); } }
}
