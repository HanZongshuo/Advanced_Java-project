package org.example.settlement.ui;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.example.settlement.SettlementQueries;
import org.example.settlement.SettlementQueries.*;

/** Independent, read-only history/receivables screens. No payment or gate action is exposed here. */
final class SettlementRecordsPane extends BorderPane implements AutoCloseable {
    private static final int SIZE = 25;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final SettlementQueries queries;
    private final boolean monthly;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().daemon().name("settlement-records").unstarted(r));
    private final TextField search = new TextField(), month = new TextField();
    private final ComboBox<String> kind = new ComboBox<>(), state = new ComboBox<>();
    private final ComboBox<RunChoice> run = new ComboBox<>();
    private final DatePicker from = new DatePicker(), through = new DatePicker();
    private final TableView<Object> table = new TableView<>();
    private final TextArea detail = new TextArea();
    private final Label summary = new Label(), pageLabel = new Label(), feedback = new Label();
    private final Button previous = new Button("Previous"), next = new Button("Next"), apply = new Button("Search / refresh"), reset = new Button("Reset filters");
    private final VBox filters;
    private int page;
    private long total, request, detailRequest;
    private boolean busy, closed;

    SettlementRecordsPane(SettlementQueries queries, boolean monthly) {
        this.queries = queries; this.monthly = monthly; setPadding(new Insets(16, 0, 0, 0));
        setId(monthly ? "monthly-ledger" : "settlement-history");
        search.setPromptText(monthly ? "Plate, user or #invoice" : "Plate, user, receipt, operation ID or #invoice");
        search.setPrefWidth(350); search.setId(monthly ? "ledger-search" : "history-search");
        run.getItems().add(new RunChoice(null)); run.getSelectionModel().selectFirst(); run.setPrefWidth(150);
        var first = new FlowPane(10, 10, search, run, apply, reset);
        kind.getItems().add("All actions"); kind.getItems().addAll(SettlementQueries.KINDS); kind.getSelectionModel().selectFirst();
        state.getItems().add("All statuses"); state.getItems().addAll(monthly ? SettlementQueries.LEDGER_STATES : SettlementQueries.STATUSES); state.getSelectionModel().selectFirst();
        month.setPromptText("YYYY-MM (all if blank)"); month.setPrefWidth(190);
        from.setPromptText("From UTC date"); through.setPromptText("Through UTC date");
        from.setPrefWidth(185); through.setPrefWidth(185);
        var second = monthly ? new FlowPane(10, 10, month, state) : new FlowPane(10, 10, kind, state, from, through);
        filters = new VBox(10, first, second);
        summary.getStyleClass().add("records-summary"); summary.setWrapText(true);
        feedback.setWrapText(true); feedback.getStyleClass().add("muted");
        var note = new Label(monthly
                ? "Staff parking receivables only; fines are paid separately. OPEN is accrued, not collected. REVIEW requires reconciliation."
                : "Only successful payments count as collected. Matching a monthly batch shows its full batch amount. Earlier records without recoverable airport scope are omitted.");
        note.setWrapText(true); note.getStyleClass().add("muted");
        var top = new VBox(10, filters, summary, note, feedback); top.setPadding(new Insets(0, 0, 12, 0)); setTop(top);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setId(monthly ? "ledger-table" : "history-table"); table.getStyleClass().add("records-table");
        table.setPlaceholder(new Label("No matching records."));
        if (monthly) {
            column("Month / invoice", 145, o -> { var r = (LedgerRow)o; return r.month() + "\n#" + r.session(); });
            column("User / plate", 200, o -> { var r = (LedgerRow)o; return r.user() + "\n" + r.plate(); });
            column("Amount", 125, o -> { var r = (LedgerRow)o; return r.currency() + " " + r.amount(); });
            column("Status", 90, o -> ((LedgerRow)o).state());
        } else {
            column("Virtual time (UTC)", 175, o -> time(((Operation)o).at()).replace(" UTC", ""));
            column("Action / status", 175, o -> { var r = (Operation)o; return r.kind() + "\n" + r.status(); });
            column("Plate / user", 175, o -> { var r = (Operation)o; return (r.kind().equals("MONTHLY") ? "Monthly batch" : value(r.plate())) + "\n" + value(r.user()); });
            column("Attempted amount", 135, o -> { var r = (Operation)o; return r.amount() == null ? "—" : r.currency() + " " + r.amount(); });
        }
        detail.setEditable(false); detail.setWrapText(true); detail.setId(monthly ? "ledger-detail" : "history-detail");
        detail.setText("Select a record to inspect its details.");
        var details = new VBox(8, new Label(monthly ? "Monthly entry / collection receipt" : "Operation receipt / monthly batch items"), detail);
        VBox.setVgrow(detail, Priority.ALWAYS); details.setMinWidth(285); details.setPrefWidth(360);
        var split = new SplitPane(table, details); split.setDividerPositions(.66); setCenter(split);
        var bottom = new HBox(12, previous, pageLabel, next); bottom.setPadding(new Insets(12, 0, 0, 0)); setBottom(bottom);
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> inspect(selected));
        apply.setOnAction(e -> { page = 0; refresh(); }); search.setOnAction(e -> { page = 0; refresh(); }); month.setOnAction(e -> { page = 0; refresh(); });
        reset.setOnAction(e -> {
            search.clear(); month.clear(); kind.getSelectionModel().selectFirst(); state.getSelectionModel().selectFirst();
            run.getSelectionModel().selectFirst(); from.setValue(null); through.setValue(null); from.getEditor().clear(); through.getEditor().clear();
            page = 0; refresh();
        });
        previous.setOnAction(e -> { if (page > 0) { page--; refresh(); } });
        next.setOnAction(e -> { if (((long)page + 1) * SIZE < total) { page++; refresh(); } });
        controls(false);
    }

    void refresh() {
        if (closed || busy) return;
        final HistoryFilter history;
        final LedgerFilter ledger;
        try {
            Long selectedRun = run.getValue() == null ? null : run.getValue().id();
            // Commit typed dates, so the visible filter always matches the query.
            if (!monthly) { from.commitValue(); through.commitValue(); }
            history = monthly ? null : new HistoryFilter(search.getText(), option(kind), option(state), from.getValue(), through.getValue(), selectedRun, page, SIZE);
            ledger = monthly ? new LedgerFilter(search.getText(), month.getText(), option(state), selectedRun, page, SIZE) : null;
        } catch (RuntimeException error) { feedback.setText("Invalid filter: " + error.getMessage()); return; }
        Object selected = table.getSelectionModel().getSelectedItem();
        long ticket = ++request; ++detailRequest; controls(true); feedback.setText("Loading saved records…");
        worker.execute(() -> {
            try {
                List<Run> runs = queries.runs();
                HistoryPage h = monthly ? null : queries.history(history);
                LedgerPage l = monthly ? queries.ledger(ledger) : null;
                Platform.runLater(() -> {
                    if (closed || ticket != request) return;
                    RunChoice selectedRun = run.getValue(); run.getItems().setAll(new RunChoice(null));
                    for (Run r : runs) run.getItems().add(new RunChoice(r.id()));
                    run.setValue(run.getItems().contains(selectedRun) ? selectedRun : run.getItems().getFirst());
                    total = monthly ? l.total() : h.total();
                    List<?> rows = monthly ? l.rows() : h.rows(); table.getItems().setAll(rows);
                    summary.setText(monthly ? ledgerSummary(l) : "Matching operations: " + h.total() + "   ·   Failed / blocked: " + h.failures()
                            + "\nCollected in matching results: " + (h.collected().isEmpty() ? "0" : String.join("  |  ", h.collected().stream().map(Object::toString).toList())));
                    pageLabel.setText("Page " + (page + 1) + " / " + Math.max(1, (total + SIZE - 1) / SIZE) + "   ·   " + total + " matching records · " + SIZE + " per page");
                    feedback.setText("Read-only results · Amounts in different currencies are kept separate · Dates use virtual UTC time");
                    controls(false);
                    if (page > 0 && rows.isEmpty()) { page = (int)Math.max(0, (total - 1) / SIZE); refresh(); return; }
                    Object restore = rows.stream().filter(row -> same(row, selected)).map(row -> (Object)row).findFirst().orElse(rows.isEmpty() ? null : rows.getFirst());
                    if (restore != null) table.getSelectionModel().select(restore); else inspect(null);
                });
            } catch (Exception error) { Platform.runLater(() -> { if (!closed && ticket == request) { controls(false); feedback.setText("Query failed: " + error.getMessage()); } }); }
        });
    }

    private void inspect(Object selected) {
        long ticket = ++detailRequest;
        if (selected == null) { detail.setText("No record selected."); return; }
        String prefix;
        String operation;
        if (selected instanceof LedgerRow r) {
            prefix = "INVOICE #" + r.session() + " · Run #" + r.run() + "\nUser: " + r.user() + "\nPlate: " + r.plate()
                    + "\nCategory: " + r.category() + "\nBilling month: " + r.month() + "\nAccrued: " + r.currency() + " " + r.amount()
                    + "\nPosted: " + time(r.postedAt()) + "\nStatus: " + r.state() + "\n"
                    + (r.state().equals("OPEN") ? "Awaiting month-end collection. Failed attempts do not settle this entry.\n" : r.state().equals("REVIEW") ? "Linked collection is inconsistent; this entry is not counted as paid.\n" : "Collected: " + time(r.paidAt()) + "\n")
                    + "\n";
            operation = r.operation();
        } else { prefix = ""; operation = ((Operation)selected).id(); }
        if (operation == null) { detail.setText(prefix); return; }
        detail.setText(prefix + "Loading saved receipt…");
        worker.execute(() -> {
            try {
                Optional<Receipt> receipt = queries.receipt(operation);
                String text = prefix + receipt.map(SettlementRecordsPane::receiptText).orElse("No scoped receipt is available for this entry.");
                Platform.runLater(() -> { if (!closed && ticket == detailRequest) { detail.setText(text); detail.positionCaret(0); } });
            } catch (Exception error) { Platform.runLater(() -> { if (!closed && ticket == detailRequest) detail.setText(prefix + "Receipt query failed: " + error.getMessage()); }); }
        });
    }

    private static String receiptText(Receipt receipt) {
        Operation r = receipt.operation();
        var text = new StringBuilder("OPERATION\n").append(r.id()).append("\nRun: #").append(r.run())
                .append("\nTime: ").append(time(r.at())).append("\nAction: ").append(r.kind()).append("\nResult: ").append(r.status())
                .append("\nInvoice: ").append(r.session() == null ? "Not linked / batch" : "#" + r.session())
                .append("\nUser: ").append(value(r.user())).append("\nPlate: ").append(value(r.plate()))
                .append("\nObserved plate: ").append(value(r.observedPlate())).append("\nGate: ").append(value(r.gate()))
                .append("\nBilling month: ").append(value(r.month())).append("\nMethod: ").append(value(r.method()))
                .append("\nAttempted amount: ").append(r.amount() == null ? "Not charged" : r.currency() + " " + r.amount())
                .append("\nCollected amount: ").append(r.status().equals("SUCCESS") ? r.currency() + " " + r.amount() : "0")
                .append("\nProvider / permit reference: ").append(value(r.reference()))
                .append("\nResult message: ").append(r.message());
        if (r.expires() != null) text.append("\nPermit expiry: ").append(time(r.expires()));
        if (r.kind().equals("MONTHLY")) {
            text.append("\n\nBATCH INVOICE SNAPSHOT (this attempt)\n");
            if (receipt.items().isEmpty()) text.append("No invoice items were selected for collection.");
            for (BatchItem item : receipt.items()) text.append("#").append(item.session()).append(" · ").append(item.plate())
                    .append(" · ").append(item.currency()).append(' ').append(item.amount()).append('\n');
            text.append("\nA failed batch leaves these entries outstanding.");
        }
        return text.toString();
    }
    private static String ledgerSummary(LedgerPage p) {
        var text = new StringBuilder("Matching monthly entries: ").append(p.total());
        if (p.totals().isEmpty()) text.append("\nAccrued: 0  ·  Collected: 0  ·  Outstanding: 0");
        for (LedgerTotal t : p.totals()) text.append("\n").append(t.currency()).append("   Accrued: ").append(t.accrued())
                .append("   Collected: ").append(t.paid()).append("   Outstanding: ").append(t.open()).append("   Review: ").append(t.review());
        return text.toString();
    }
    private void controls(boolean loading) {
        busy = loading; filters.setDisable(loading); table.setDisable(loading);
        previous.setDisable(loading || page == 0); next.setDisable(loading || ((long)page + 1) * SIZE >= total);
    }
    private void column(String name, double width, Function<Object, String> value) {
        var c = new TableColumn<Object, String>(name); c.setPrefWidth(width); c.setSortable(false);
        c.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue()))); table.getColumns().add(c);
    }
    private static boolean same(Object a, Object b) {
        return a instanceof Operation x && b instanceof Operation y ? x.id().equals(y.id())
                : a instanceof LedgerRow u && b instanceof LedgerRow v && u.session() == v.session();
    }
    private static String option(ComboBox<String> box) { return box.getSelectionModel().getSelectedIndex() <= 0 ? "" : box.getValue(); }
    private static String value(String value) { return value == null || value.isBlank() ? "Not recorded" : value; }
    private static String time(Long at) { return at == null ? "Not recorded" : TIME.format(Instant.ofEpochSecond(at)); }
    private record RunChoice(Long id) { @Override public String toString() { return id == null ? "All runs" : "Run #" + id; } }
    @Override public void close() { closed = true; ++request; ++detailRequest; worker.shutdownNow(); }
}
