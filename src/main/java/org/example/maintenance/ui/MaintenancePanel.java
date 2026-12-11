/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance.ui;

import static org.example.maintenance.Maintenance.*;
import static org.example.maintenance.DeviceGateway.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.example.maintenance.MaintenanceService;

public final class MaintenancePanel extends BorderPane implements AutoCloseable {
    private static final int SIZE = 50;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final MaintenanceService service;
    private final Runnable changed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().daemon().name("bay-maintenance").unstarted(r));
    private final TextField search = new TextField(), reason = new TextField("Local maintenance demonstration"), delay = new TextField("0");
    private final ChoiceBox<String> zone = new ChoiceBox<>(), access = new ChoiceBox<>();
    private final ChoiceBox<Component> component = new ChoiceBox<>();
    private final ChoiceBox<Simulation> outcome = new ChoiceBox<>();
    private final ComboBox<FaultChoice> upcoming = new ComboBox<>();
    private final TableView<Bay> table = new TableView<>();
    private final Label selection = new Label("Select a bay"), state = new Label(), feedback = new Label(), pager = new Label();
    private final Label matchingValue = new Label("—"), restrictedValue = new Label("—"), faultyValue = new Label("—"),
            allocationStatus = new Label("No selection"), selectionTime = new Label(), vehicleStatus = new Label("—"),
            cameraStatus = new Label("—"), sensorStatus = new Label("—");
    private final TextArea history = new TextArea();
    private final Button refresh = new Button("Refresh"), reset = new Button("Reset filters"), inject = new Button("Simulate fault"),
            close = new Button("Close for maintenance"), test = new Button("Run self-test"), repair = new Button("Repair & self-test"),
            reopen = new Button("Reopen bay"), cancel = new Button("Cancel scheduled fault"), previous = new Button("Previous"), next = new Button("Next");
    private int page;
    private long total, detailTicket, observedClock = Long.MIN_VALUE;
    private boolean busy, closed;

    public MaintenancePanel(MaintenanceService service, List<String> zones, Runnable changed) {
        this.service = service; this.changed = changed; setPadding(new Insets(18, 24, 18, 24));
        getStyleClass().add("maintenance-panel");
        getStylesheets().add(MaintenancePanel.class.getResource("/maintenance-dashboard.css").toExternalForm());
        var title = label("Bay maintenance", "maintenance-page-title");
        var note = label("Inspect devices, manage bay access and review maintenance history.", "muted");
        var identity = new VBox(3, title, note);
        search.setPromptText("Search bay ID"); search.setId("maintenance-search"); search.setPrefWidth(230);
        zone.getItems().add("All zones"); zone.getItems().addAll(zones); zone.getSelectionModel().selectFirst(); zone.setId("maintenance-zone");
        access.getItems().setAll("ALL", "CLOSED", "FAULT", "READY", "OPEN"); access.getSelectionModel().selectFirst(); access.setId("maintenance-access");
        refresh.setId("refresh-maintenance"); refresh.getStyleClass().add("maintenance-primary"); feedback.setWrapText(true);
        feedback.getStyleClass().add("maintenance-feedback"); feedback.setManaged(false); feedback.setVisible(false);
        feedback.textProperty().addListener((obs, old, text) -> { boolean show = text != null && !text.isBlank(); feedback.setManaged(show); feedback.setVisible(show); });
        var metrics = new HBox(12, metric("Matching bays", matchingValue, "Current filters", ""),
                metric("Closed to allocation", restrictedValue, "Airport-wide", "maintenance-warning"),
                metric("Device faults", faultyValue, "Airport-wide", "maintenance-danger"));
        metrics.setPrefWidth(700); metrics.setMinWidth(560);
        identity.setMinWidth(250); identity.setPrefWidth(420);
        var heading = new HBox(18, identity, spacer(), metrics); heading.setAlignment(Pos.CENTER_LEFT);
        var filters = new FlowPane(10, 8, field("Bay ID", search), field("Zone", zone), field("Allocation access", access),
                field("Actions", new HBox(8, refresh, reset)));
        filters.getStyleClass().add("maintenance-filter-card");
        var head = new VBox(12, heading, filters, feedback); head.setPadding(new Insets(0, 0, 12, 0)); setTop(head);
        table.setId("maintenance-bays"); table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        column("Bay / zone", 160, b -> b.spot() + "\n" + b.zone());
        column("Vehicle state", 110, Bay::physical);
        column("Camera", 85, b -> b.cameraOk() ? "HEALTHY" : "FAULT");
        column("Sensor", 85, b -> b.sensorOk() ? "HEALTHY" : "FAULT");
        column("Allocation access", 155, Bay::access);
        table.setPlaceholder(new Label("No matching bays."));
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, b) -> inspect(b));
        component.getItems().setAll(Component.values()); component.getSelectionModel().selectFirst(); component.setId("maintenance-component");
        outcome.getItems().setAll(Simulation.values()); outcome.getSelectionModel().selectFirst(); outcome.setId("maintenance-self-test-result");
        reason.setId("maintenance-reason"); reason.setPromptText("Reason (up to 160 characters)");
        delay.setId("maintenance-fault-delay"); delay.setPrefWidth(100);
        inject.setId("inject-device-fault"); close.setId("close-maintenance-bay"); test.setId("test-bay-device"); repair.setId("repair-bay-device"); reopen.setId("reopen-maintenance-bay");
        selection.getStyleClass().add("maintenance-title"); state.setWrapText(true); state.getStyleClass().add("maintenance-message");
        selectionTime.getStyleClass().add("muted"); allocationStatus.getStyleClass().add("maintenance-badge");
        history.setEditable(false); history.setWrapText(true); history.setPrefRowCount(5); history.setId("maintenance-history");
        var statusGrid = new GridPane(); statusGrid.setHgap(8);
        for (int i = 0; i < 3; i++) { var constraint = new ColumnConstraints(); constraint.setPercentWidth(100.0 / 3); statusGrid.getColumnConstraints().add(constraint); }
        statusGrid.add(statusField("Vehicle", vehicleStatus), 0, 0); statusGrid.add(statusField("Camera", cameraStatus), 1, 0); statusGrid.add(statusField("Sensor", sensorStatus), 2, 0);
        var detailHeading = new HBox(8, selection, spacer(), allocationStatus); detailHeading.setAlignment(Pos.CENTER_LEFT);
        var devices = new FlowPane(8, 8, new Label("Device"), component, new Label("Self-test result"), outcome);
        var actions = new GridPane(); actions.setHgap(8); actions.setVgap(8);
        for (int i = 0; i < 2; i++) { var constraint = new ColumnConstraints(); constraint.setPercentWidth(50); actions.getColumnConstraints().add(constraint); }
        for (Button b : List.of(test, repair, close, reopen)) b.setMaxWidth(Double.MAX_VALUE);
        repair.getStyleClass().add("maintenance-primary"); reopen.getStyleClass().add("maintenance-success"); close.getStyleClass().add("maintenance-warning-button");
        actions.add(test, 0, 0); actions.add(repair, 1, 0); actions.add(close, 0, 1); actions.add(reopen, 1, 1);
        var policy = label("Repair the faulty device with a passing self-test, then reopen the bay. Existing vehicles keep their parking timer.", "muted");
        var historyPane = new TitledPane("Recent bay history (latest 100)", history); historyPane.setExpanded(false); historyPane.setAnimated(false); historyPane.setId("maintenance-history-section");
        var policyPane = new TitledPane("How maintenance affects allocation", policy); policyPane.setExpanded(false); policyPane.setAnimated(false);
        var reasonRow = new HBox(8, label("Reason", "maintenance-field-label"), reason); reasonRow.setAlignment(Pos.CENTER_LEFT); HBox.setHgrow(reason, Priority.ALWAYS);
        var detail = new VBox(8, detailHeading, selectionTime, statusGrid, state, reasonRow,
                devices, actions, historyPane, policyPane);
        detail.getStyleClass().add("maintenance-card"); detail.setMinWidth(365); detail.setPrefWidth(490);
        var scroll = new ScrollPane(detail); scroll.setFitToWidth(true); scroll.setMinWidth(390);
        var tableHeading = new HBox(8, label("Parking bays", "maintenance-section-title"), spacer(), label("Select a row to inspect a bay", "muted"));
        tableHeading.setAlignment(Pos.CENTER_LEFT); tableHeading.getStyleClass().add("maintenance-list-heading");
        var pagination = new HBox(10, previous, pager, spacer(), next); pagination.setAlignment(Pos.CENTER_LEFT); pagination.getStyleClass().add("maintenance-pagination");
        var list = new VBox(tableHeading, table, pagination); list.getStyleClass().add("maintenance-list-card"); list.setMinWidth(510); VBox.setVgrow(table, Priority.ALWAYS);
        var split = new SplitPane(list, scroll); split.getStyleClass().add("maintenance-split"); split.setDividerPositions(.59); setCenter(split);
        upcoming.setId("scheduled-device-faults"); upcoming.setPrefWidth(760); cancel.setId("cancel-device-fault");
        var simulation = new VBox(10, label("Send a simulated device fault to the selected bay. A delay of 0 reports it now.", "muted"),
                new FlowPane(9, 9, new Label("Fault delay (virtual seconds)"), delay, inject),
                new FlowPane(9, 9, new Label("Upcoming faults"), upcoming, cancel),
                label("Scheduled faults run when Play / Step advances virtual time. Maintenance records survive restart.", "muted"));
        var simulationPane = new TitledPane("Device simulation & scheduled faults", simulation); simulationPane.setExpanded(false); simulationPane.setAnimated(false); simulationPane.setId("maintenance-simulation-section");
        var bottom = new VBox(simulationPane);
        bottom.setPadding(new Insets(10, 0, 0, 0)); setBottom(bottom);
        refresh.setOnAction(e -> refresh()); search.setOnAction(e -> { page = 0; refresh(); });
        zone.setOnAction(e -> { page = 0; refresh(); }); access.setOnAction(e -> { page = 0; refresh(); });
        reset.setOnAction(e -> { search.clear(); zone.getSelectionModel().selectFirst(); access.getSelectionModel().selectFirst(); page = 0; refresh(); });
        previous.setOnAction(e -> { if (page > 0) { page--; refresh(); } }); next.setOnAction(e -> { if (((long)page + 1) * SIZE < total) { page++; refresh(); } });
        inject.setOnAction(e -> {
            Bay b = selected(); if (b == null) return;
            try {
                long seconds = Long.parseLong(delay.getText().strip()); Component device = component.getValue(); String why = reason.getText(); String key = key();
                if (seconds < 0 || seconds > 86400) throw new IllegalArgumentException("Use 0–86400 virtual seconds");
                act(() -> seconds == 0 ? service.fault(key, b.spot(), device, why) : service.schedule(key, b.spot(), device, seconds, why));
            } catch (RuntimeException error) { feedback.setText(error.getMessage()); }
        });
        close.setOnAction(e -> { Bay b = selected(); if (b != null) { String why = reason.getText(); act(() -> service.close(key(), b.spot(), b.revision(), why)); } });
        test.setOnAction(e -> selfTest(false)); repair.setOnAction(e -> selfTest(true));
        reopen.setOnAction(e -> { Bay b = selected(); if (b != null) act(() -> service.reopen(key(), b.spot(), b.revision())); });
        cancel.setOnAction(e -> { FaultChoice fault = upcoming.getValue(); if (fault != null) act(() -> service.cancel(key(), fault.fault().id())); });
        controls(false);
    }
    public void refreshAt(long clock) {
        if (!busy && observedClock != clock) { observedClock = clock; refresh(); }
    }
    public void refresh() {
        if (busy || closed) return;
        String term = search.getText(), area = zone.getSelectionModel().getSelectedIndex() <= 0 ? "" : zone.getValue(), filter = access.getValue();
        Bay selected = selected(); controls(true);
        worker.execute(() -> {
            try {
                Page result = service.page(term, area, filter, page, SIZE);
                Platform.runLater(() -> {
                    if (closed) return; total = result.total();
                    table.getItems().setAll(result.bays()); matchingValue.setText(Long.toString(total));
                    restrictedValue.setText(Long.toString(result.restricted())); faultyValue.setText(Long.toString(result.faulty()));
                    pager.setText("Page " + (page + 1) + " / " + Math.max(1, (total + SIZE - 1) / SIZE) + " · " + SIZE + " per page");
                    FaultChoice old = upcoming.getValue(); upcoming.getItems().setAll(result.upcoming().stream().map(FaultChoice::new).toList());
                    upcoming.setValue(old == null ? null : upcoming.getItems().stream().filter(f -> f.fault().id() == old.fault().id()).findFirst().orElse(null));
                    if (upcoming.getValue() == null && !upcoming.getItems().isEmpty()) upcoming.getSelectionModel().selectFirst();
                    controls(false);
                    if (page > 0 && result.bays().isEmpty()) { page = (int)Math.max(0, (total - 1) / SIZE); refresh(); return; }
                    Bay target = result.bays().stream().filter(b -> selected != null && selected.spot().equals(b.spot())).findFirst().orElse(result.bays().isEmpty() ? null : result.bays().getFirst());
                    if (target != null) table.getSelectionModel().select(target); else inspect(null);
                });
            } catch (Exception error) { fail(error); }
        });
    }
    private void inspect(Bay b) {
        long request = ++detailTicket;
        if (b == null) { selection.setText("Select a bay"); selectionTime.setText(""); state.setText("");
            for (Label status : List.of(allocationStatus, vehicleStatus, cameraStatus, sensorStatus)) badge(status, "—");
            history.clear(); buttons(); return; }
        selection.setText(b.spot()); selectionTime.setText("Zone " + b.zone() + "  ·  Run #" + b.run() + "  ·  " + time(b.at()));
        badge(allocationStatus, b.access()); badge(vehicleStatus, b.physical());
        badge(cameraStatus, b.cameraOk() ? "HEALTHY" : "FAULT"); badge(sensorStatus, b.sensorOk() ? "HEALTHY" : "FAULT");
        state.setText(b.message()); buttons();
        worker.execute(() -> {
            try {
                List<History> rows = service.history(b.spot()); var text = new StringBuilder();
                for (History h : rows) text.append(time(h.at())).append(" · ").append(h.kind()).append(" · ").append(h.status())
                        .append(h.component() == null ? "" : " · " + h.component()).append("\n").append(h.message())
                        .append(h.session() == null ? "" : "\nSession #" + h.session()).append(h.target() == null ? "" : " → " + h.target()).append("\n\n");
                Platform.runLater(() -> { if (!closed && request == detailTicket) { history.setText(text.isEmpty() ? "No maintenance changes recorded for this bay." : text.toString()); history.positionCaret(0); } });
            } catch (Exception error) { Platform.runLater(() -> { if (!closed && request == detailTicket) history.setText("History unavailable: " + error.getMessage()); }); }
        });
    }
    private void selfTest(boolean repair) {
        Bay b = selected(); if (b == null) return;
        Component device = component.getValue(); Simulation result = outcome.getValue();
        act(() -> service.test(key(), b.spot(), b.revision(), device, result, repair));
    }
    private void act(Callable<Result> command) {
        if (busy || closed) return; controls(true); feedback.setText("Saving maintenance operation…");
        worker.execute(() -> {
            try {
                Result result = command.call();
                Platform.runLater(() -> { if (!closed) { controls(false); feedback.setText(result.status() + " · " + result.message()); changed.run(); refresh(); } });
            } catch (Exception error) { fail(error); }
        });
    }
    private void fail(Exception error) { Platform.runLater(() -> { if (!closed) { controls(false); feedback.setText("Maintenance unavailable: " + error.getMessage()); } }); }
    private Bay selected() { return table.getSelectionModel().getSelectedItem(); }
    private void controls(boolean value) {
        busy = value; table.setDisable(value); refresh.setDisable(value); reset.setDisable(value); search.setDisable(value); zone.setDisable(value); access.setDisable(value);
        previous.setDisable(value || page == 0); next.setDisable(value || ((long)page + 1) * SIZE >= total);
        cancel.setDisable(value || upcoming.getItems().isEmpty()); buttons();
    }
    private void buttons() { boolean disabled = busy || selected() == null; for (Button b : List.of(inject, close, test, repair, reopen)) b.setDisable(disabled); }
    private void column(String name, double width, Function<Bay, String> value) {
        var c = new TableColumn<Bay, String>(name); c.setPrefWidth(width); c.setSortable(false);
        c.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        if (!name.equals("Bay / zone")) c.setCellFactory(column -> new TableCell<>() {
            private final Label status = new Label();
            @Override protected void updateItem(String text, boolean empty) {
                super.updateItem(text, empty); setText(null);
                if (empty || text == null) setGraphic(null); else { badge(status, text); setGraphic(status); }
            }
        });
        table.getColumns().add(c);
    }
    private static Region spacer() { var region = new Region(); HBox.setHgrow(region, Priority.ALWAYS); return region; }
    private static VBox field(String name, javafx.scene.Node control) { return new VBox(4, label(name, "maintenance-field-label"), control); }
    private static VBox statusField(String name, Label value) { var box = field(name, value); box.getStyleClass().add("maintenance-device-status"); return box; }
    private static VBox metric(String name, Label value, String detail, String accent) {
        value.getStyleClass().add("maintenance-metric-value");
        var row = new HBox(10, new VBox(3, label(name, "maintenance-field-label"), label(detail, "muted")), spacer(), value); row.setAlignment(Pos.CENTER_LEFT);
        var box = new VBox(row);
        box.getStyleClass().add("maintenance-metric"); if (!accent.isBlank()) box.getStyleClass().add(accent);
        box.setMinWidth(0); box.setMaxWidth(Double.MAX_VALUE); HBox.setHgrow(box, Priority.ALWAYS); return box;
    }
    private static void badge(Label label, String text) {
        label.setText(text); label.getStyleClass().setAll("maintenance-badge");
        label.getStyleClass().add(switch (text) {
            case "FAULT", "DEVICE FAULT" -> "badge-danger";
            case "READY TO REOPEN", "MANUAL CLOSURE", "UNAVAILABLE", "OVERTIME" -> "badge-warning";
            case "HEALTHY", "OPEN", "AVAILABLE" -> "badge-success";
            default -> "badge-neutral";
        });
    }
    private static Label label(String text, String style) { var l = new Label(text); l.getStyleClass().add(style); l.setWrapText(true); return l; }
    private static String key() { return UUID.randomUUID().toString(); }
    private static String time(long at) { return TIME.format(Instant.ofEpochSecond(at)); }
    private record FaultChoice(Fault fault) { @Override public String toString() { return "#" + fault.id() + " · " + time(fault.at()) + " · " + fault.spot() + " · " + fault.component(); } }
    @Override public void close() { closed = true; ++detailTicket; worker.shutdownNow(); }
}
