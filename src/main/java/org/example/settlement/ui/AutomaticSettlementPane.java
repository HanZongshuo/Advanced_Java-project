/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement.ui;

import org.example.simulation.demo.AutomaticDemoPolicy;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.example.simulation.demo.AutomaticDemoPolicy.Scenario;
import org.example.simulation.demo.DemoAutomaticSettlement;
import org.example.settlement.AutomaticSettlement.Job;

final class AutomaticSettlementPane extends BorderPane implements AutoCloseable {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final DemoAutomaticSettlement service;
    private final Runnable changed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().daemon().name("automatic-collection-ui").unstarted(r));
    private final TableView<Job> table = new TableView<>();
    private final ChoiceBox<Scenario> subscription = new ChoiceBox<>(), monthly = new ChoiceBox<>();
    private final Label summary = new Label(), rules = new Label(), feedback = new Label();
    private final TextArea detail = new TextArea();
    private final Button refresh = new Button("Refresh jobs"), save = new Button("Save bank simulation"), retry = new Button("Retry selected REVIEW job");
    private long run = -1;
    private boolean busy, closed;
    AutomaticSettlementPane(DemoAutomaticSettlement service, Runnable changed, boolean simulationControls) {
        this.service = service; this.changed = changed; setPadding(new Insets(16, 0, 0, 0));
        subscription.getItems().setAll(Scenario.values()); monthly.getItems().setAll(Scenario.values());
        subscription.setId("automatic-subscription-scenario"); monthly.setId("automatic-monthly-scenario");
        save.setId("save-automatic-policy"); retry.setId("retry-automatic-job"); refresh.setId("refresh-automatic-jobs");
        var title = new Label("Automatic subscription & monthly collection"); title.getStyleClass().add("section");
        var note = new Label("Subscriptions are collected at the exit camera. Staff accounts are collected at 00:00 UTC on the first day of the next virtual month. Fines remain payable separately."); note.setWrapText(true);
        var hint = new Label("Close this window and use airport Play / Step to advance time. DECLINE_ONCE / ERROR_ONCE fail the first attempt of a batch, then approve its retry. No real money is collected."); hint.setWrapText(true);
        var choices = new FlowPane(10, 8, new Label("Subscription bank"), subscription, new Label("Monthly bank"), monthly, save);
        choices.setVisible(simulationControls); choices.setManaged(simulationControls);
        hint.setVisible(simulationControls); hint.setManaged(simulationControls);
        rules.setWrapText(true); feedback.setWrapText(true);
        var head = new VBox(10, title, note, hint, summary, rules, choices, new HBox(10, refresh, retry), feedback);
        head.setPadding(new Insets(0, 0, 14, 0)); setTop(head);
        table.setId("automatic-jobs"); table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        column("Job / user", 180, j -> "#" + j.id() + "\n" + j.user());
        column("Type / month", 145, j -> j.kind() + (j.month().isEmpty() ? "" : "\n" + j.month()));
        column("State", 95, Job::state); column("Next attempt (UTC)", 180, j -> j.state().equals("PENDING") || j.state().equals("RETRY") ? time(j.dueAt()) : "—");
        column("Attempts / failures", 130, j -> j.attempts() + " / " + j.failures()); column("Last result", 115, j -> j.result() == null ? "—" : j.result());
        table.setPlaceholder(new Label("No automatic jobs yet. Subscription jobs begin at exit; monthly jobs begin when staff parking is accrued."));
        detail.setEditable(false); detail.setWrapText(true); detail.setId("automatic-job-detail");
        table.getSelectionModel().selectedItemProperty().addListener((o, old, j) -> show(j));
        var split = new SplitPane(table, detail); split.setDividerPositions(.74); setCenter(split);
        setBottom(new Label("Latest 100 jobs for this airport/run · PENDING / RETRY advance automatically · REVIEW requires operator action · Receipts remain in Settlement history"));
        refresh.setOnAction(e -> refresh());
        save.setOnAction(e -> { long expected = run; Scenario sub = subscription.getValue(), month = monthly.getValue(); act(() -> service.scenarios(expected, sub, month), "Bank simulation saved for the current run."); });
        retry.setOnAction(e -> { Job j = table.getSelectionModel().getSelectedItem(); if (j != null) act(() -> service.retry(run, j.id()), "Retry queued. Advance airport Play / Step to execute it."); });
        controls(false);
    }
    void refresh() {
        if (busy || closed) return; controls(true);
        worker.execute(() -> {
            try {
                var snapshot = service.demoSnapshot();
                Platform.runLater(() -> {
                    if (closed) return;
                    if (run != snapshot.run()) { subscription.setValue(snapshot.policy().subscription()); monthly.setValue(snapshot.policy().monthly()); }
                    run = snapshot.run();
                    summary.setText("Run #" + run + " · " + time(snapshot.at()) + " · Applied bank responses: subscription " + snapshot.policy().subscription() + " / monthly " + snapshot.policy().monthly());
                    rules.setText("Retry interval: subscription " + snapshot.policy().subscriptionRetry() + "s · monthly " + snapshot.policy().monthlyRetry() + "s · After " + snapshot.policy().maximumFailures() + " failed attempts: REVIEW");
                    Job selected = table.getSelectionModel().getSelectedItem(); table.getItems().setAll(snapshot.jobs());
                    Job target = snapshot.jobs().stream().filter(j -> selected != null && selected.id() == j.id()).findFirst().orElse(snapshot.jobs().isEmpty() ? null : snapshot.jobs().getFirst());
                    if (target != null) table.getSelectionModel().select(target); else show(null); controls(false);
                });
            } catch (Exception error) { fail(error); }
        });
    }
    private void show(Job j) {
        detail.setText(j == null ? "Select a collection job." : "Job #" + j.id() + " · Run #" + j.run() + "\n" + j.kind() + " · " + j.state()
                + "\nUser: " + j.user() + (j.session() == null ? "" : "\nInvoice / session: #" + j.session()) + (j.month().isEmpty() ? "" : "\nBilling month: " + j.month())
                + "\nCurrency: " + j.currency() + "\nAttempts: " + j.attempts() + "\nConsecutive failures: " + j.failures() + " / " + j.maximumFailures()
                + "\nRetry interval: " + j.retrySeconds() + " virtual seconds\nUpdated: " + time(j.updatedAt())
                + "\nOperation / receipt: " + (j.operation() == null ? "—" : j.operation()) + "\nLast result: " + (j.result() == null ? "—" : j.result()) + "\n\n" + j.message());
        retry.setDisable(busy || j == null || !j.state().equals("REVIEW"));
    }
    @FunctionalInterface private interface Command { void run() throws Exception; }
    private void act(Command command, String message) {
        if (busy || closed) return; controls(true);
        worker.execute(() -> {
            try { command.run(); Platform.runLater(() -> { if (!closed) { feedback.setText(message); controls(false); changed.run(); refresh(); } }); }
            catch (Exception error) { fail(error); }
        });
    }
    private void fail(Exception error) { Platform.runLater(() -> { if (!closed) { feedback.setText("Automatic collection unavailable: " + error.getMessage()); controls(false); } }); }
    private void controls(boolean value) { busy = value; refresh.setDisable(value); save.setDisable(value || run < 0); subscription.setDisable(value); monthly.setDisable(value); show(table.getSelectionModel().getSelectedItem()); }
    private void column(String name, int width, Function<Job, String> value) { var c = new TableColumn<Job, String>(name); c.setPrefWidth(width); c.setSortable(false); c.setCellValueFactory(v -> new ReadOnlyStringWrapper(value.apply(v.getValue()))); table.getColumns().add(c); }
    private static String time(long seconds) { return TIME.format(Instant.ofEpochSecond(seconds)); }
    @Override public void close() { closed = true; worker.shutdownNow(); }
}
