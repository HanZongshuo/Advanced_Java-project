/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.ui;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import javafx.animation.PauseTransition;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.example.billing.BillingView;
import org.example.billing.FeeQuote.SettlementRoute;
import org.example.billing.Invoice;
import org.example.model.User.UserType;

final class BillingPanel extends BorderPane {
    private static final int PAGE_SIZE = 50;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
            .withZone(ZoneOffset.UTC);
    private final TextField search = new TextField();
    private final ChoiceBox<Choice<UserType>> categories = new ChoiceBox<>();
    private final ChoiceBox<Choice<SettlementRoute>> routes = new ChoiceBox<>();
    private final TableView<Invoice> table = new TableView<>();
    private final VBox details = new VBox(10);
    private final Label count = new Label("—"), amount = new Label("—"), concessions = new Label("—"), review = new Label("—");
    private final Label pageLabel = new Label(), snapshot = new Label("Loading issued invoices…");
    private final Button previous = new Button("Previous"), next = new Button("Next");
    private final PauseTransition debounce = new PauseTransition(Duration.millis(300));
    private final Runnable refresh;
    private final java.util.function.Consumer<Invoice> settlement;
    private int page;

    BillingPanel(Runnable refresh) {
        this(refresh, null);
    }

    BillingPanel(Runnable refresh, java.util.function.Consumer<Invoice> settlement) {
        this.refresh = refresh;
        this.settlement = settlement;
        setPadding(new Insets(18, 24, 18, 24));
        var title = label("Parking bills", "section-title");
        var note = label("Invoices are issued when vehicles leave their spaces · Fees use actual parking time · Use Play / Step to continue", "muted");
        var metrics = new HBox(12, metric("Matching invoices", count), metric("Billed parking fees", amount),
                metric("Discounts / plan coverage", concessions), metric("Review required", review));
        metrics.getChildren().forEach(node -> HBox.setHgrow(node, Priority.ALWAYS));
        search.setPromptText("Search plate; use #ID for an exact invoice match"); search.setId("billing-search");
        search.setPrefWidth(235); HBox.setHgrow(search, Priority.ALWAYS);
        categories.getItems().add(new Choice<>("All users", null));
        for (var category : UserType.values()) categories.getItems().add(new Choice<>(category(category), category));
        routes.getItems().add(new Choice<>("All settlement methods", null));
        for (var route : SettlementRoute.values()) routes.getItems().add(new Choice<>(route(route), route));
        categories.getSelectionModel().selectFirst(); routes.getSelectionModel().selectFirst();
        categories.setId("billing-category"); routes.setId("billing-route");
        var clear = new Button("Reset");
        clear.setOnAction(event -> {
            search.clear(); categories.getSelectionModel().selectFirst(); routes.getSelectionModel().selectFirst();
            page = 0; debounce.stop(); refresh.run();
        });
        var filters = new HBox(10, search, categories, routes, clear); filters.setAlignment(Pos.CENTER_LEFT);
        var header = new VBox(10, title, note, metrics, filters);
        header.setPadding(new Insets(0, 0, 14, 0)); setTop(header);

        table.setId("billing-table"); table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label("No matching invoices. Invoices appear after vehicles leave their spaces."));
        column("Invoice / Plate", 160, invoice -> "#" + invoice.context().sessionId() + "\n" + invoice.context().plate());
        column("User", 110, invoice -> category(invoice.context().category()));
        column("Parking duration", 120, invoice -> duration(invoice.context().billableSeconds()));
        column("Parking fee", 110, invoice -> money(invoice.currency(), invoice.quote().parkingAmount()));
        column("Settlement route", 145, invoice -> route(invoice.quote().settlementRoute()));
        column("Issued (UTC)", 115, invoice -> time(invoice.issuedAt()));
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> showDetails(selected));
        var pager = new HBox(12, previous, pageLabel, next); pager.setAlignment(Pos.CENTER_RIGHT);
        previous.setOnAction(event -> { page--; refresh.run(); });
        next.setOnAction(event -> { page++; refresh.run(); });
        previous.setDisable(true); next.setDisable(true);
        var list = new VBox(10, table, pager); VBox.setVgrow(table, Priority.ALWAYS); HBox.setHgrow(list, Priority.ALWAYS);
        details.getStyleClass().add("card"); details.setPrefWidth(325); details.setMinWidth(290);
        var detailScroll = new ScrollPane(details); detailScroll.setFitToWidth(true);
        detailScroll.setPrefWidth(345); detailScroll.setMinWidth(305);
        detailScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        setCenter(new HBox(16, list, detailScroll)); showDetails(null);
        snapshot.getStyleClass().add("caption"); snapshot.setWrapText(true);
        var footer = new VBox(4, snapshot, label(settlement == null
                ? "Demo rates · Payments, direct debits and monthly billing have not been processed. Amounts under review are excluded from parking fee totals."
                : "LOCAL INTEGRATION COPY · Select an invoice and open payment / exit. Parking fee totals are billed amounts; receipts and collections are shown in the payment window.", "caption"));
        footer.setPadding(new Insets(12, 0, 0, 0)); setBottom(footer);
        debounce.setOnFinished(event -> { page = 0; refresh.run(); });
        search.textProperty().addListener((obs, old, value) -> debounce.playFromStart());
        categories.valueProperty().addListener((obs, old, value) -> filterChanged());
        routes.valueProperty().addListener((obs, old, value) -> filterChanged());
    }

    BillingView.Filter filter() {
        return new BillingView.Filter(search.getText(), categories.getValue().value(), routes.getValue().value(), page, PAGE_SIZE);
    }

    void update(BillingView view) {
        if (!view.filter().equals(filter())) return;
        // A changing result set can shrink while a later page is selected.
        int lastPage = (int) Math.max(0, (view.matchCount() - 1) / PAGE_SIZE);
        if (page > lastPage) { page = lastPage; refresh.run(); return; }
        Invoice selected = table.getSelectionModel().getSelectedItem();
        if (!List.copyOf(table.getItems()).equals(view.invoices())) {
            table.getItems().setAll(view.invoices());
            Invoice keep = selected == null ? null : view.invoices().stream()
                    .filter(invoice -> invoice.context().sessionId() == selected.context().sessionId()).findFirst().orElse(null);
            if (keep != null) table.getSelectionModel().select(keep);
            else if (!view.invoices().isEmpty()) table.getSelectionModel().selectFirst();
            else showDetails(null);
        }
        count.setText(String.format("%,d", view.matchCount()));
        amount.setText(totals(view, BillingView.CurrencyTotals::parkingAmount));
        concessions.setText(totals(view, total -> total.discountAmount().add(total.coveredAmount())));
        review.setText(Long.toString(view.totals().stream().mapToLong(BillingView.CurrencyTotals::reviewCount).sum()));
        long pages = Math.max(1, (view.matchCount() + PAGE_SIZE - 1) / PAGE_SIZE);
        pageLabel.setText("Page " + (page + 1) + " / " + pages + " · " + PAGE_SIZE + " per page");
        previous.setDisable(page == 0); next.setDisable(page + 1 >= pages);
        snapshot.setText(view.initialized() ? "Invoices as of virtual time " + time(view.asOf()) + " UTC · Current airport only · Totals follow active filters"
                : "No invoices issued yet. Use Play or Step; invoices are generated when vehicles leave their spaces.");
    }

    private void filterChanged() { page = 0; debounce.stop(); refresh.run(); }

    private void showDetails(Invoice invoice) {
        details.getChildren().setAll(label("Invoice details", "section-title"));
        if (invoice == null) { details.getChildren().add(label("Select an invoice to view its fee breakdown.", "muted")); return; }
        var context = invoice.context(); var quote = invoice.quote();
        details.getChildren().add(label("#" + context.sessionId() + " · " + context.plate(), "billing-detail-title"));
        if (settlement != null) {
            var open = new Button("Open payment / exit"); open.setId("open-settlement");
            open.setOnAction(event -> settlement.accept(invoice)); details.getChildren().add(open);
        }
        details.getChildren().add(label(money(invoice.currency(), quote.parkingAmount()), "billing-amount"));
        details.getChildren().add(label(route(quote.settlementRoute()), "mode-tag"));
        detail("User category", category(context.category()));
        detail("Actual parking duration", duration(context.billableSeconds()));
        detail("Parked / Left space (UTC)", time(context.parkedAt()) + " → " + time(context.leftSpotAt()));
        detail("Billing units (rounded up)", quote.fullWeeks() + " wk + " + quote.tailDays() + " d + " + quote.tailHours() + " h");
        detail("Base parking fee", money(invoice.currency(), quote.baseAmount()));
        detail("User / subscription discount", "− " + money(invoice.currency(), quote.discountAmount()));
        detail("Plan coverage", "− " + money(invoice.currency(), quote.subscriptionCoveredAmount()));
        if (quote.requiresReview()) details.getChildren().add(label(reviewReason(quote.reviewReason()), "alert-warning"));
        detail("Subscription", context.hasValidSubscription() ? "Valid · " + context.subscriptionNumber() : "No valid subscription");
        detail("Rate version", invoice.policyId() + (invoice.demonstration() ? " (demo)" : ""));
        detail("Issued (UTC)", time(invoice.issuedAt()));
        details.getChildren().add(label("Rates and parking facts are saved at issue time. Later rate changes do not recalculate this invoice.", "caption"));
    }

    private void detail(String name, String value) {
        var row = new VBox(3, label(name, "caption"), label(value, ""));
        row.getStyleClass().add("detail-line"); details.getChildren().add(row);
    }

    private void column(String title, double width, Function<Invoice, String> value) {
        var column = new TableColumn<Invoice, String>(title); column.setPrefWidth(width);
        column.setMinWidth(75); column.setSortable(false);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        table.getColumns().add(column);
    }

    private static VBox metric(String title, Label value) {
        value.getStyleClass().add("billing-metric"); value.setWrapText(true);
        var card = new VBox(5, label(title, "caption"), value); card.getStyleClass().add("card");
        card.setMaxWidth(Double.MAX_VALUE); card.setPrefWidth(240); return card;
    }

    private static Label label(String text, String style) {
        var label = new Label(text); label.setWrapText(true);
        if (!style.isEmpty()) label.getStyleClass().add(style); return label;
    }

    private static String totals(BillingView view, Function<BillingView.CurrencyTotals, BigDecimal> value) {
        return view.totals().isEmpty() ? "—" : view.totals().stream()
                .map(total -> money(total.currency(), value.apply(total))).collect(Collectors.joining("\n"));
    }

    private static String money(String currency, BigDecimal value) { return value == null ? "Under review" : currency + " " + value.toPlainString(); }
    private static String time(long at) { return TIME.format(Instant.ofEpochSecond(at)); }
    private static String duration(long seconds) {
        long days = seconds / 86400, hours = seconds % 86400 / 3600, minutes = seconds % 3600 / 60;
        return (days > 0 ? days + "d " : "") + hours + "h " + minutes + "m " + seconds % 60 + "s";
    }

    private static String category(UserType category) {
        return switch (category) {
            case OCCASIONAL -> "Occasional"; case SUBSCRIBER -> "Subscriber";
            case AIRPORT_EMPLOYEE -> "Airport employee"; case AIRLINE_STAFF -> "Airline staff";
            case PROFESSIONAL_TRANSPORT_OPERATOR -> "Transport operator";
        };
    }

    private static String route(SettlementRoute route) {
        return switch (route) {
            case DIGITAL_PAYMENT -> "Digital payment"; case AUTOMATIC_DEBIT -> "Subscription debit";
            case MONTHLY_ACCOUNT -> "Monthly account"; case SUBSCRIPTION_COVERED -> "Subscription covered";
            case REVIEW_REQUIRED -> "Review required";
        };
    }

    private static String reviewReason(String reason) {
        return switch (reason) {
            case "IDENTITY_NOT_VERIFIED" -> "Identity has not been verified. The parking fee requires review.";
            case "PROFESSIONAL_SUBSCRIPTION_REQUIRED" -> "No valid transport subscription. The billing method requires review.";
            case "PROFESSIONAL_STAY_EXCEEDS_24_HOURS" -> "Transport parking exceeds 24 hours. The excess-stay rate requires review.";
            default -> "The billing rules require manual review.";
        };
    }

    private record Choice<T>(String label, T value) { @Override public String toString() { return label; } }
}
