/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.io.InputStreamReader;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import org.example.model.User.UserType;

/** Standalone demo and read-only invoice query; no changes to the existing JavaFX screen. */
public final class BillingMain {
    private BillingMain() { }
    public static void main(String[] args) {
        try { execute(args); }
        catch (IOException | SQLException | IllegalArgumentException e) {
            System.err.println("Billing command failed: " + e.getMessage()); System.exit(1);
        }
    }

    private static void execute(String[] args) throws IOException, SQLException {
        String selection = args.length == 0 ? "--demo" : args[0];
        if (selection.equals("--demo") && args.length <= 1) { demo(); return; }
        if (args.length > 2 || (!selection.startsWith("--session=") && !selection.startsWith("--run=")))
            throw new IllegalArgumentException("Usage: BillingMain [--demo | --session=ID | --run=ID] [--jdbc=URL]");
        String url = profileUrl();
        if (args.length == 2) {
            if (!args[1].startsWith("--jdbc=")) throw new IllegalArgumentException("Second option must be --jdbc=URL");
            url = args[1].substring(7);
        }
        long id = Long.parseLong(selection.substring(selection.indexOf('=') + 1));
        if (id <= 0) throw new IllegalArgumentException("ID must be positive");
        String user = System.getenv("MIA_DB_USER");
        if (user == null || user.isBlank()) throw new IllegalArgumentException("Set MIA_DB_USER for invoice queries");
        try (var connection = DriverManager.getConnection(url, user, System.getenv().getOrDefault("MIA_DB_PASSWORD", ""))) {
            connection.setReadOnly(true);
            BillingRepository repository = new BillingRepository();
            if (selection.startsWith("--session=")) {
                var invoice = repository.find(connection, id);
                if (invoice.isEmpty()) System.out.println("No issued invoice for session " + id);
                else print(invoice.get());
            } else {
                var invoices = repository.findByRun(connection, id, 100);
                System.out.println("Invoices for run " + id + " (latest 100): " + invoices.size());
                for (Invoice invoice : invoices) print(invoice);
            }
        }
    }

    private static String profileUrl() throws IOException {
        Properties profiles = new Properties();
        try (var input = BillingMain.class.getResourceAsStream("/airports.properties")) {
            if (input == null) throw new IOException("Missing airports.properties");
            profiles.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        }
        String active = profiles.getProperty("activeAirport", "").trim();
        String url = profiles.getProperty(active + ".jdbcUrl", "").trim();
        if (active.isEmpty() || url.isEmpty()) throw new IOException("Missing active airport JDBC configuration");
        return url;
    }

    private static void demo() throws IOException {
        TariffPolicy policy = TariffPolicy.loadDefault();
        FeeCalculator calculator = new FeeCalculator(policy);
        System.out.println((policy.demonstration() ? "DEMONSTRATION POLICY: " : "POLICY: ") + policy.id() + " / " + policy.currency());
        System.out.println(policy.description());
        System.out.println("Parking fees only. Settlement routes below are instructions, not executed payments.");
        for (UserType category : UserType.values()) {
            BillingContext context = context(category, 7200);
            print(new Invoice(context, policy.id(), policy.snapshot(), policy.currency(), policy.demonstration(), calculator.calculate(context), context.leftSpotAt()));
        }
        for (long seconds : new long[] { 86400, 4 * 86400L, 7 * 86400L, 16 * 86400L }) {
            BillingContext context = context(UserType.OCCASIONAL, seconds);
            print(new Invoice(context, policy.id(), policy.snapshot(), policy.currency(), policy.demonstration(), calculator.calculate(context), context.leftSpotAt()));
        }
        BillingContext overLimit = context(UserType.PROFESSIONAL_TRANSPORT_OPERATOR, 86401);
        print(new Invoice(overLimit, policy.id(), policy.snapshot(), policy.currency(), policy.demonstration(), calculator.calculate(overLimit), overLimit.leftSpotAt()));
    }

    private static BillingContext context(UserType type, long seconds) {
        return new BillingContext(type.ordinal() + 1, 1, "DEMO", "DEMO-" + type.ordinal(), type, true,
                type == UserType.OCCASIONAL ? null : "DEMO-SUB", type != UserType.OCCASIONAL, 0, seconds, seconds);
    }

    private static void print(Invoice invoice) {
        var context = invoice.context(); var quote = invoice.quote();
        System.out.printf("session=%d plate=%s type=%s seconds=%d base=%s discount=%s covered=%s parking=%s %s route=%s%n",
                context.sessionId(), context.plate(), context.category(), context.billableSeconds(), amount(quote.baseAmount()),
                amount(quote.discountAmount()), amount(quote.subscriptionCoveredAmount()), amount(quote.parkingAmount()),
                invoice.currency(), quote.settlementRoute());
        System.out.printf("  units: %d week(s) + %d day(s) + %d hour(s); policy=%s; demonstration=%s; review=%s%n",
                quote.fullWeeks(), quote.tailDays(), quote.tailHours(), invoice.policyId(), invoice.demonstration(), quote.reviewReason());
    }
    private static String amount(BigDecimal value) { return value == null ? "UNDETERMINED" : value.toPlainString(); }
}
