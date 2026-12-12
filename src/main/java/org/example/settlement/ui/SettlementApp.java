/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement.ui;

import org.example.simulation.demo.PaymentOutcome;

import org.example.simulation.demo.DemoSettlementService;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import org.example.settlement.*;
import org.example.settlement.Settlement.*;

public final class SettlementApp {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> Thread.ofPlatform().daemon().name("settlement-db").unstarted(task));
    private final TableView<Row> table = new TableView<>();
    private final Label clock = new Label(), title = new Label("Select a parking invoice"), balance = new Label(), gateState = new Label("BARRIER CLOSED");
    private final Label breakdown = new Label(), explanation = new Label();
    private final TextField month = new TextField();
    private final ChoiceBox<Method> method = new ChoiceBox<>();
    private final ChoiceBox<PaymentOutcome> response = new ChoiceBox<>();
    private final TextArea log = new TextArea();
    private final Button digital = new Button("Pay digital balance"), automatic = new Button("Manual subscription debit"),
            monthly = new Button("Manual monthly collection"), refresh = new Button("Refresh");
    private DemoSettlementService service;
    private Quote quote;
    private boolean busy, rendering, closed;
    private final DemoSettlementService.Connections connections;
    private final String airport;
    private final PaymentGateway payments;
    private final Runnable changed;

    private SettlementApp(DemoSettlementService.Connections connections, String airport, PaymentGateway payments, Runnable changed) {
        this.connections = connections;
        this.airport = airport;
        this.payments = java.util.Objects.requireNonNull(payments);
        this.changed = changed;
    }

    public static Stage openPayment(javafx.stage.Window owner, DemoSettlementService.Connections connections,
            String airport, PaymentGateway payments, Long session, Runnable changed) {
        var app = new SettlementApp(connections, airport, payments, changed);
        var stage = new Stage();
        stage.initOwner(owner);
        app.showStage(stage, session);
        return stage;
    }

    private static String key() { return UUID.randomUUID().toString(); }

    private void showStage(Stage stage, Long initialSession) {
        service = new DemoSettlementService(connections, airport, payments);
        var root = new BorderPane(); root.setPadding(new Insets(12));
        var heading = label("Payment & exit gate", "heading");
        var boundary = label("Pay digital fees and fines here. Use Play / Step in the airport dashboard to process the exit and scheduled debits.", "notice");
        var topRow = new HBox(12, heading, stretch(), clock, refresh); topRow.setAlignment(Pos.CENTER_LEFT);
        var header = new VBox(10, topRow, boundary); header.setPadding(new Insets(0, 0, 16, 0)); root.setTop(header);

        table.setId("settlement-invoices"); table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        column("Invoice / Plate", 180, row -> "#" + row.sessionId() + "\n" + row.plate());
        column("User category", 195, row -> row.category().replace('_', ' '));
        column("Airport state", 115, Row::sourceState);
        table.setPlaceholder(new Label("No issued invoices for the current airport/run."));
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, row) -> {
            if (!rendering && row != null) load(row.sessionId());
        });
        var left = new VBox(10, label("Issued parking invoices · latest 200", "section"), table,
                label("Choose an invoice. Staff parking is accrued to a monthly account; fines remain payable at exit.", "muted"));
        left.setMinWidth(0); left.setPrefWidth(430); HBox.setHgrow(left, Priority.ALWAYS); VBox.setVgrow(table, Priority.ALWAYS);
        balance.getStyleClass().add("balance"); title.getStyleClass().add("section");
        gateState.getStyleClass().add("gate-state"); breakdown.setWrapText(true); explanation.setWrapText(true);
        method.getItems().setAll(Method.BANK_CARD, Method.MOBILE_PAYMENT, Method.SUBSCRIPTION_CARD); method.getSelectionModel().selectFirst();
        response.getItems().setAll(PaymentOutcome.values()); response.getSelectionModel().selectFirst(); response.setDisable(!service.simulationAvailable());
        month.setPromptText("YYYY-MM");
        var paymentOptions = new HBox(10, new VBox(5, label("Digital method", "muted"), method), new VBox(5, label("Simulated provider", "muted"), response));
        var paymentActions = new FlowPane(10, 10, digital, automatic);
        var monthActions = new HBox(10, month, monthly); month.setPrefWidth(100);
        var detail = new VBox(13, title, balance, breakdown, explanation, gateState,
                new Separator(), paymentOptions, paymentActions,
                new Separator(), label("Staff monthly account", "section"), monthActions);
        detail.getStyleClass().add("card"); detail.setMinWidth(0); detail.setPrefWidth(480); detail.setMaxWidth(Double.MAX_VALUE);
        var scroll = new ScrollPane(detail); scroll.setFitToWidth(true); scroll.setMinWidth(0); scroll.setPrefWidth(490); HBox.setHgrow(scroll, Priority.ALWAYS);
        var workbench = new BorderPane(); workbench.setCenter(new HBox(10, left, scroll));
        log.setEditable(false); log.setWrapText(true); log.setPrefRowCount(2); log.setId("settlement-log");
        var bottom = new VBox(6, label("Operation results · SIM references represent simulated receipts", "muted"), log);
        bottom.setPadding(new Insets(15, 0, 0, 0)); workbench.setBottom(bottom);
        var queries = new SettlementQueries(connections, airport);
        var history = new SettlementRecordsPane(queries, false);
        var ledger = new SettlementRecordsPane(queries, true);
        var tabs = new TabPane(new Tab("Payment & gate", workbench), new Tab("Settlement history", history), new Tab("Monthly ledger", ledger));
        var automation = AutomaticSettlement.enabled() ? new AutomaticSettlementPane(new org.example.simulation.demo.DemoAutomaticSettlement(connections, airport), changed, service.simulationAvailable()) : null;
        if (automation != null) {
            tabs.getTabs().add(new Tab("Automatic collection", automation));
        }
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getSelectionModel().selectedIndexProperty().addListener((obs, old, selected) -> {
            if (selected.intValue() == 1) history.refresh();
            if (selected.intValue() == 2) ledger.refresh();
            if (selected.intValue() == 3 && automation != null) automation.refresh();
        });
        root.setCenter(tabs);
        digital.setOnAction(event -> {
            Quote current = quote; Method selected = method.getValue(); PaymentOutcome answer = response.getValue();
            act(() -> service.payDigital(key(), current.sessionId(), current.digitalDue(), selected, answer));
        });
        automatic.setOnAction(event -> {
            Quote current = quote; PaymentOutcome answer = response.getValue();
            act(() -> service.debitSubscription(key(), current.sessionId(), current.automaticDue(), answer));
        });
        monthly.setOnAction(event -> {
            Quote current = quote; String period = month.getText().strip(); PaymentOutcome answer = response.getValue();
            act(() -> service.debitMonth(key(), current.userId(), period, current.currency(), answer));
        });
        refresh.setOnAction(event -> load(quote == null ? null : quote.sessionId()));
        var bounds = javafx.stage.Screen.getPrimary().getVisualBounds();
        double width = Math.min(1100, bounds.getWidth() * .94);
        double height = Math.min(760, bounds.getHeight() * .90);
        var scene = new Scene(root, width, height);
        scene.getStylesheets().add(SettlementApp.class.getResource("/settlement-dashboard.css").toExternalForm());
        stage.setTitle(airport + " Payment & Exit"); stage.setMinWidth(Math.min(760, width)); stage.setMinHeight(Math.min(480, height));
        stage.setResizable(true);
        stage.setScene(scene);
        stage.setOnHidden(event -> {
            closed = true;
            worker.shutdownNow();
            history.close();
            ledger.close();
            if (automation != null) automation.close();
        });
        stage.show();
        stage.setX(bounds.getMinX() + (bounds.getWidth() - stage.getWidth()) / 2);
        stage.setY(bounds.getMinY() + (bounds.getHeight() - stage.getHeight()) / 2);
        load(initialSession);
    }

    private void load(Long selected) {
        if (busy || closed) return; setBusy(true);
        worker.execute(() -> {
            try {
                List<Row> rows = service.list();
                Long target = selected == null && !rows.isEmpty() ? rows.getFirst().sessionId() : selected;
                Quote next = target == null ? null : service.quote(target);
                Platform.runLater(() -> {
                    if (closed) return;
                    rendering = true; table.getItems().setAll(rows);
                    if (target != null) rows.stream().filter(row -> row.sessionId() == target).findFirst().ifPresent(row -> table.getSelectionModel().select(row));
                    rendering = false; show(next, true); setBusy(false);
                });
            } catch (Exception error) { fail(error); }
        });
    }

    private void act(Callable<Result> action) {
        if (busy || quote == null) return;
        long session = quote.sessionId(); setBusy(true);
        worker.execute(() -> {
            try {
                Result result = action.call(); Quote next = service.quote(session);
                Platform.runLater(() -> {
                    if (closed) return;
                    log.appendText(result.status() + " · " + result.message()
                            + (result.amount() == null ? "" : " · " + money(result.currency(), result.amount()))
                            + (result.reference() == null ? "" : " · " + result.reference()) + "\n");
                    show(next, false); setBusy(false); changed.run();
                });
            } catch (Exception error) { fail(error); }
        });
    }

    private void show(Quote next, boolean selection) {
        quote = next;
        if (next == null) { title.setText("No issued invoices"); balance.setText("—"); breakdown.setText(""); explanation.setText("Invoices appear after a vehicle leaves its parking space."); return; }
        title.setText("#" + next.sessionId() + " · " + next.plate());
        clock.setText(TIME.format(Instant.ofEpochSecond(next.virtualAt())));
        balance.setText(next.passed() ? "Passage recorded" : next.blocked() != null ? "Settlement blocked" : "Digital due  " + money(next.currency(), next.digitalDue()));
        var text = new StringBuilder("Parking fee: ").append(money(next.currency(), next.parking()))
                .append("\nApplicable fines: ").append(money(next.currency(), next.fines()))
                .append("\nDigital payments recorded: ").append(money(next.currency(), next.digitalPaid()))
                .append("\nSubscription debit due: ").append(money(next.currency(), next.automaticDue()))
                .append("\nStaff monthly account: ").append(next.route() != org.example.billing.FeeQuote.SettlementRoute.MONTHLY_ACCOUNT ? "NOT APPLICABLE"
                        : next.monthlyPosted() ? next.monthlyPaid() ? "PAID" : "POSTED / NOT YET COLLECTED" : "NOT POSTED")
                .append("\nSettlement route: ").append(next.route().name().replace('_', ' '));
        for (Fine fine : next.items()) text.append("\n• ").append(fine.type().replace('_', ' ')).append(": ")
                .append(money(next.currency(), fine.payable())).append(fine.waived() ? " (waived after correction)" : "");
        breakdown.setText(text.toString());
        explanation.setText(next.passed() ? "Passage already recorded."
                : next.blocked() != null ? "BLOCKED: " + next.blocked()
                : AutomaticSettlement.enabled() ? "Subscription parking is debited automatically at exit. Staff parking is collected after its virtual UTC month ends. Pay immediate digital fees and fines here."
                : "Parking and fines must be cleared before passage. Staff parking may be accrued for month-end debit.");
        if (selection) month.setText(next.billingMonth());
        gateState.setText(next.passed() ? "PASSAGE RECORDED"
                : next.blocked() != null ? "AIRPORT EXIT BLOCKED"
                : next.digitalDue().signum() > 0 ? "DIGITAL PAYMENT REQUIRED"
                : next.automaticDue().signum() > 0 && AutomaticSettlement.enabled()
                        ? "AUTOMATIC DEBIT PENDING · CONTINUE PLAY / STEP"
                : next.automaticDue().signum() > 0 ? "SUBSCRIPTION DEBIT REQUIRED"
                : "CONTINUE AIRPORT SIMULATION TO CHECK PASSAGE");
    }

    private void setBusy(boolean value) {
        busy = value; table.setDisable(value); refresh.setDisable(value); method.setDisable(value); response.setDisable(value || !service.simulationAvailable());
        month.setDisable(value);
        boolean blocked = value || quote == null || quote.blocked() != null;
        digital.setDisable(blocked || quote.digitalDue().signum() == 0);
        automatic.setDisable(blocked || quote.automaticDue().signum() == 0);
        monthly.setDisable(value || quote == null || !quote.monthlyPosted());
    }
    private void fail(Exception error) {
        Platform.runLater(() -> { if (!closed) { log.appendText("ERROR · " + error.getMessage() + "\n"); setBusy(false); } });
    }
    private void column(String name, double width, java.util.function.Function<Row, String> value) {
        var column = new TableColumn<Row, String>(name); column.setPrefWidth(width); column.setSortable(false);
        column.setCellValueFactory(item -> new ReadOnlyStringWrapper(value.apply(item.getValue()))); table.getColumns().add(column);
    }
    private static Label label(String text, String style) { var label = new Label(text); label.getStyleClass().add(style); label.setWrapText(true); return label; }
    private static Region stretch() { var region = new Region(); HBox.setHgrow(region, Priority.ALWAYS); return region; }
    private static String money(String currency, BigDecimal value) { return value == null ? "Under review" : currency + " " + value.toPlainString(); }
}
