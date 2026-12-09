/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement.ui;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.application.Application;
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
import org.example.settlement.demo.DemoData;

public final class SettlementApp extends Application {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> Thread.ofPlatform().daemon().name("settlement-db").unstarted(task));
    private final TableView<Row> table = new TableView<>();
    private final Label clock = new Label(), title = new Label("Select a parking invoice"), balance = new Label(), gateState = new Label("BARRIER CLOSED");
    private final Label breakdown = new Label(), explanation = new Label();
    private final TextField plate = new TextField(), gateId = new TextField("EXIT-1"), month = new TextField();
    private final ChoiceBox<Method> method = new ChoiceBox<>();
    private final ChoiceBox<Simulation> response = new ChoiceBox<>();
    private final TextArea log = new TextArea();
    private final Button digital = new Button("Pay digital balance"), automatic = new Button("Run subscription debit"),
            exit = new Button("Request exit"), pass = new Button("Confirm passage"), monthly = new Button("Process monthly debit"),
            refresh = new Button("Refresh"), advance = new Button("+60 virtual seconds (demo)");
    private SettlementService service;
    private SimulatedExitGate barrier;
    private Quote quote;
    private Long expires;
    private boolean busy, rendering, closed;
    private SettlementService.Connections connections = SettlementApp::connect;
    private String airport = System.getenv().getOrDefault("SETTLEMENT_AIRPORT", "DEMO");
    private Long initialSession;
    private boolean integrated;
    private Runnable changed = () -> { };

    public static Stage openPayment(javafx.stage.Window owner, SettlementService.Connections connections,
            String airport, long session, Runnable changed) {
        var app = new SettlementApp(); app.connections = connections; app.airport = airport;
        app.initialSession = session; app.integrated = true; app.changed = changed;
        var stage = new Stage(); stage.initOwner(owner); app.start(stage); return stage;
    }

    public static void main(String[] args) throws Exception {
        Class.forName("com.mysql.cj.jdbc.Driver");
        if (List.of(args).contains("--setup-demo")) {
            try (var c = rawConnection()) { DemoData.initialize(c, required("SETTLEMENT_DEMO_DATADIR"), true); }
        } else if (List.of(args).contains("--init")) {
            try (var c = connect()) { SettlementSchema.initialize(c); }
        }
        launch(args);
    }

    private static Connection connect() throws java.sql.SQLException {
        var connection = rawConnection();
        String database = System.getenv("SETTLEMENT_DATABASE");
        if (database != null && !database.isBlank()) {
            try { connection.setCatalog(database); }
            catch (java.sql.SQLException error) { connection.close(); throw error; }
        }
        return connection;
    }
    private static Connection rawConnection() throws java.sql.SQLException {
        return DriverManager.getConnection(required("SETTLEMENT_URL"), required("SETTLEMENT_USER"), System.getenv().getOrDefault("SETTLEMENT_PASSWORD", ""));
    }
    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Set " + name);
        return value;
    }
    private static String key() { return UUID.randomUUID().toString(); }

    @Override public void start(Stage stage) {
        service = new SettlementService(connections, airport, PaymentGateway.simulated());
        barrier = new SimulatedExitGate(service);
        var root = new BorderPane(); root.setPadding(new Insets(22));
        var heading = label("Payment & exit gate", "heading");
        var intro = label(integrated ? "LOCAL COPY · Simulated payments · Airport EXIT connected"
                : "LOCAL EXPERIMENT · Simulated payments · Separate exit gate", "muted");
        var boundary = label(integrated
                ? "Digital fees and fines are paid here. Subscription debit and staff month-end collection run automatically with airport Play / Step. Inspect jobs in Automatic collection."
                : "This window controls the new gate module. The original simulator's EXIT flow is unchanged and is not intercepted.", "notice");
        var topRow = new HBox(12, heading, stretch(), clock, refresh); topRow.setAlignment(Pos.CENTER_LEFT);
        var header = new VBox(10, topRow, intro, boundary); header.setPadding(new Insets(0, 0, 16, 0)); root.setTop(header);

        table.setId("settlement-invoices"); table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        column("Invoice / Plate", 180, row -> "#" + row.sessionId() + "\n" + row.plate());
        column("User category", 195, row -> row.category().replace('_', ' '));
        column(integrated ? "Airport state" : "Legacy state", 115, Row::sourceState);
        table.setPlaceholder(new Label("No issued invoices for the current airport/run."));
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, row) -> {
            if (!rendering && row != null) { barrier.close(); expires = null; load(row.sessionId()); }
        });
        var left = new VBox(10, label("Issued parking invoices · latest 200", "section"), table,
                label("Choose an invoice. Staff parking is accrued to a monthly account; fines remain payable at exit.", "muted"));
        left.setPrefWidth(520); HBox.setHgrow(left, Priority.ALWAYS); VBox.setVgrow(table, Priority.ALWAYS);
        balance.getStyleClass().add("balance"); title.getStyleClass().add("section");
        gateState.getStyleClass().add("gate-state"); breakdown.setWrapText(true); explanation.setWrapText(true);
        method.getItems().setAll(Method.BANK_CARD, Method.MOBILE_PAYMENT, Method.SUBSCRIPTION_CARD); method.getSelectionModel().selectFirst();
        response.getItems().setAll(Simulation.values()); response.getSelectionModel().selectFirst();
        plate.setPromptText("Observed exit plate"); gateId.setPromptText("Exit gate ID"); month.setPromptText("YYYY-MM");
        var paymentOptions = new HBox(10, new VBox(5, label("Digital method", "muted"), method), new VBox(5, label("Simulated provider", "muted"), response));
        var paymentActions = new FlowPane(10, 10, digital, automatic);
        var gateInputs = new HBox(10, plate, gateId); HBox.setHgrow(plate, Priority.ALWAYS); gateId.setPrefWidth(110);
        var gateActions = new HBox(10, exit, pass); exit.getStyleClass().add("primary");
        var monthActions = new HBox(10, month, monthly); month.setPrefWidth(100);
        var detail = new VBox(13, title, balance, breakdown, explanation, new Separator(), paymentOptions, paymentActions,
                new Separator(), label("Exit camera / barrier", "section"), gateInputs, gateState, gateActions,
                new Separator(), label("Staff monthly account", "section"), monthActions, advance);
        detail.getStyleClass().add("card"); detail.setPrefWidth(610); detail.setMaxWidth(Double.MAX_VALUE);
        var scroll = new ScrollPane(detail); scroll.setFitToWidth(true); scroll.setPrefWidth(635); HBox.setHgrow(scroll, Priority.ALWAYS);
        var workbench = new BorderPane(); workbench.setCenter(new HBox(18, left, scroll));
        log.setEditable(false); log.setWrapText(true); log.setPrefRowCount(4); log.setId("settlement-log");
        var bottom = new VBox(6, label("Operation results · SIM references represent simulated receipts", "muted"), log);
        bottom.setPadding(new Insets(15, 0, 0, 0)); workbench.setBottom(bottom);
        var queries = new SettlementQueries(connections, airport);
        var history = new SettlementRecordsPane(queries, false);
        var ledger = new SettlementRecordsPane(queries, true);
        var tabs = new TabPane(new Tab("Payment & gate", workbench), new Tab("Settlement history", history), new Tab("Monthly ledger", ledger));
        var automation = integrated && AutomaticSettlement.enabled() ? new AutomaticSettlementPane(new AutomaticSettlement(connections, airport), changed) : null;
        if (automation != null) {
            tabs.getTabs().add(new Tab("Automatic collection", automation));
            automatic.setText("Manual subscription retry"); monthly.setText("Manual monthly collection");
        }
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getSelectionModel().selectedIndexProperty().addListener((obs, old, selected) -> {
            if (selected.intValue() == 1) history.refresh();
            if (selected.intValue() == 2) ledger.refresh();
            if (selected.intValue() == 3 && automation != null) automation.refresh();
        });
        root.setCenter(tabs);
        digital.setOnAction(event -> {
            Quote current = quote; Method selected = method.getValue(); Simulation answer = response.getValue();
            act(() -> service.payDigital(key(), current.sessionId(), current.digitalDue(), selected, answer));
        });
        automatic.setOnAction(event -> {
            Quote current = quote; Simulation answer = response.getValue();
            act(() -> service.debitSubscription(key(), current.sessionId(), current.automaticDue(), answer));
        });
        exit.setOnAction(event -> {
            Quote current = quote; String observed = plate.getText().strip(), gate = gateId.getText().strip();
            act(() -> barrier.request(key(), current.sessionId(), observed, gate));
        });
        pass.setOnAction(event -> act(() -> barrier.pass(key())));
        monthly.setOnAction(event -> {
            Quote current = quote; String period = month.getText().strip(); Simulation answer = response.getValue();
            act(() -> service.debitMonth(key(), current.userId(), period, current.currency(), answer));
        });
        refresh.setOnAction(event -> load(quote == null ? null : quote.sessionId()));
        advance.setVisible(!integrated && System.getenv("SETTLEMENT_DEMO_DATADIR") != null); advance.setManaged(advance.isVisible());
        if (integrated) {
            exit.setVisible(false); exit.setManaged(false); pass.setVisible(false); pass.setManaged(false);
            plate.setEditable(false); gateId.setEditable(false);
        }
        advance.setOnAction(event -> act(() -> {
            try (var c = connect()) { DemoData.advance(c, required("SETTLEMENT_DEMO_DATADIR"), 60); }
            return new Result(key(), Status.NOTHING_DUE, null, null, "Demo clock advanced by 60 virtual seconds", null, null);
        }));
        var scene = new Scene(root, 1280, 900);
        scene.getStylesheets().add(SettlementApp.class.getResource("/settlement-dashboard.css").toExternalForm());
        stage.setTitle(integrated ? "Payment & Exit — Airport Integration (Local Copy)" : "Payment & Exit — Local Experiment"); stage.setMinWidth(1050); stage.setMinHeight(730);
        stage.setScene(scene); stage.setOnHidden(event -> { closed = true; barrier.close(); worker.shutdownNow(); history.close(); ledger.close(); if (automation != null) automation.close(); }); stage.show();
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
                    if (result.status() == Status.ALLOW) expires = result.expiresAt();
                    if (barrier.permitId() == null) expires = null;
                    log.appendText(result.status() + " · " + result.message()
                            + (result.amount() == null ? "" : " · " + money(result.currency(), result.amount()))
                            + (result.reference() == null ? "" : " · " + result.reference()) + "\n");
                    show(next, false); setBusy(false); changed.run();
                });
            } catch (Exception error) { barrier.close(); fail(error); }
        });
    }

    private void show(Quote next, boolean selection) {
        quote = next;
        if (next == null) { title.setText("No issued invoices"); balance.setText("—"); breakdown.setText(""); explanation.setText("Run the separate demo setup or select an airport that has issued invoices."); return; }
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
                : integrated && AutomaticSettlement.enabled() ? "Subscription parking is debited automatically at exit. Staff parking is collected after its virtual UTC month ends. Pay immediate digital fees and fines here."
                : "Parking and fines must be cleared before passage. Staff parking may be accrued for month-end debit.");
        if (selection) { plate.setText(next.plate()); month.setText(next.billingMonth()); }
        if (expires != null && next.virtualAt() >= expires) { barrier.close(); expires = null; }
        gateState.setText(barrier.permitId() == null ? next.passed() ? "PASSAGE RECORDED · BARRIER CLOSED" : "BARRIER CLOSED"
                : "BARRIER OPEN · Expires " + TIME.format(Instant.ofEpochSecond(expires)));
        if (integrated && !next.passed()) gateState.setText(next.blocked() != null ? "AIRPORT EXIT BLOCKED"
                : "AIRPORT EXIT · " + (next.digitalDue().signum() > 0 ? "DIGITAL PAYMENT REQUIRED"
                : next.automaticDue().signum() > 0 && AutomaticSettlement.enabled() ? "AUTOMATIC DEBIT PENDING · CONTINUE PLAY / STEP"
                : next.automaticDue().signum() > 0 ? "PAYMENT REQUIRED" : "CONTINUE AIRPORT SIMULATION TO CHECK / PASS"));
    }

    private void setBusy(boolean value) {
        busy = value; table.setDisable(value); refresh.setDisable(value); advance.setDisable(value); method.setDisable(value); response.setDisable(value);
        plate.setDisable(value); gateId.setDisable(value); month.setDisable(value);
        boolean blocked = value || quote == null || quote.blocked() != null;
        digital.setDisable(blocked || quote.digitalDue().signum() == 0);
        automatic.setDisable(blocked || quote.automaticDue().signum() == 0);
        exit.setDisable(blocked); pass.setDisable(value || barrier.permitId() == null);
        monthly.setDisable(value || quote == null || !quote.monthlyPosted());
    }
    private void fail(Exception error) {
        Platform.runLater(() -> { if (!closed) { log.appendText("ERROR · " + error.getMessage() + "\n"); expires = null; gateState.setText("BARRIER CLOSED"); setBusy(false); } });
    }
    private void column(String name, double width, java.util.function.Function<Row, String> value) {
        var column = new TableColumn<Row, String>(name); column.setPrefWidth(width); column.setSortable(false);
        column.setCellValueFactory(item -> new ReadOnlyStringWrapper(value.apply(item.getValue()))); table.getColumns().add(column);
    }
    private static Label label(String text, String style) { var label = new Label(text); label.getStyleClass().add(style); label.setWrapText(true); return label; }
    private static Region stretch() { var region = new Region(); HBox.setHgrow(region, Priority.ALWAYS); return region; }
    private static String money(String currency, BigDecimal value) { return value == null ? "Under review" : currency + " " + value.toPlainString(); }
}
