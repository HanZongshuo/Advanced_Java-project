/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance.ui;

import org.example.simulation.demo.DeviceOutcome;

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
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.example.simulation.demo.DemoMaintenanceService;

import org.example.ui.OperationsView;

public final class MaintenancePanel extends BorderPane implements AutoCloseable {
    private static final int SIZE = 50;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final DemoMaintenanceService service;
    private final Runnable changed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().daemon().name("bay-maintenance").unstarted(r));
    private final TextField search = new TextField(), reason = new TextField("Local maintenance demonstration"), delay = new TextField("0");
    private final ChoiceBox<String> zone = new ChoiceBox<>(), access = new ChoiceBox<>();
    private final ChoiceBox<Component> component = new ChoiceBox<>();
    private final ChoiceBox<DeviceOutcome> outcome = new ChoiceBox<>();
    private final ComboBox<FaultChoice> upcoming = new ComboBox<>();
    private final TableView<Bay> table = new TableView<>();
    private final Label matching = new Label("—"), restricted = new Label("—"), faulty = new Label("—");
    private final Label selection = new Label("Select a bay"), selectionTime = label("", "muted");
    private final Label allocationStatus = new Label(), vehicleStatus = new Label(), cameraStatus = new Label(), sensorStatus = new Label();
    private final Label state = new Label(), feedback = new Label(), pager = new Label();
    private final TextArea history = new TextArea();
    private final Button refresh = new Button("Refresh"), reset = new Button("Reset filters"), inject = new Button("Simulate fault"),
            close = new Button("Close for maintenance"), test = new Button("Run self-test"), repair = new Button("Repair & self-test"),
            reopen = new Button("Reopen bay"), cancel = new Button("Cancel scheduled fault"), previous = new Button("Previous"), next = new Button("Next");
    private int page;
    private long total, detailTicket, observedClock = Long.MIN_VALUE;
    private boolean busy, closed;

    public MaintenancePanel(DemoMaintenanceService service, List<String> zones, Runnable changed) {
        this.service = service; this.changed = changed; getStyleClass().addAll("ops-page", "maintenance-panel");
        getStylesheets().add(MaintenancePanel.class.getResource("/maintenance-dashboard.css").toExternalForm());
        var title = label("Maintenance", "gate-page-title");
        search.setPromptText("Search bay ID"); search.setId("maintenance-search"); search.setPrefWidth(230);
        zone.getItems().add("All zones"); zone.getItems().addAll(zones); zone.getSelectionModel().selectFirst(); zone.setId("maintenance-zone");
        access.getItems().setAll("ALL", "CLOSED", "FAULT", "READY", "OPEN"); access.getSelectionModel().selectFirst(); access.setId("maintenance-access");
        refresh.setId("refresh-maintenance");
        feedback.setWrapText(true);
        feedback.managedProperty().bind(feedback.textProperty().isNotEmpty());
        var filters = new FlowPane(9, 9, search, zone, access, refresh, reset);
        var metrics = new HBox(10, metric("Matching bays", matching),
                metric("Closed to allocation · airport", restricted), metric("Device faults · airport", faulty));
        var head = new VBox(8, title, filters, metrics, feedback);
        head.setPadding(new Insets(0, 0, 12, 0));
        setTop(head);
        table.setId("maintenance-bays"); table.getStyleClass().add("gate-table"); table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getColumns().add(column("Bay", 146, Bay::spot));
        statusColumn("Occupancy", 105, Bay::physical);
        statusColumn("Camera", 85, b -> b.cameraOk() ? "HEALTHY" : "FAULT");
        statusColumn("Sensor", 85, b -> b.sensorOk() ? "HEALTHY" : "FAULT");
        statusColumn("Access", 125, Bay::access);
        table.setPlaceholder(new Label("No matching bays."));
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, b) -> inspect(b));
        component.getItems().setAll(Component.values()); component.getSelectionModel().selectFirst(); component.setId("maintenance-component");
        outcome.getItems().setAll(DeviceOutcome.values()); outcome.getSelectionModel().selectFirst(); outcome.setId("maintenance-self-test-result"); outcome.setDisable(!service.simulationAvailable());
        reason.setId("maintenance-reason"); reason.setPromptText("Reason (up to 160 characters)");
        delay.setId("maintenance-fault-delay"); delay.setPrefWidth(100);
        inject.setId("inject-device-fault"); close.setId("close-maintenance-bay"); test.setId("test-bay-device"); repair.setId("repair-bay-device"); reopen.setId("reopen-maintenance-bay");
        selection.getStyleClass().add("maintenance-title"); state.setWrapText(true); history.setEditable(false); history.setWrapText(true); history.setPrefRowCount(8); history.setId("maintenance-history");
        var devices = new FlowPane(9, 9, new Label("Device"), component, new Label("Simulated self-test"), outcome);
        var actions = new FlowPane(9, 9, repair, reopen, test, inject, close);
        var policy = label("After a reported fault, run Repair & self-test, then Reopen bay.", "muted");
        var delayOptions = new TitledPane("Fault scheduling",
                new FlowPane(8, 8, new Label("Delay (virtual seconds)"), delay));
        delayOptions.setExpanded(false);
        var historyPane = new TitledPane("Bay history", history);
        historyPane.setExpanded(false);
        var statuses = new FlowPane(10, 8, statusField("Allocation", allocationStatus), statusField("Occupancy", vehicleStatus),
                statusField("Camera", cameraStatus), statusField("Sensor", sensorStatus));
        var controls = new VBox(8, selectionTime, statuses, state, devices, reason, actions, policy, delayOptions, historyPane);
        controls.visibleProperty().bind(table.getSelectionModel().selectedItemProperty().isNotNull());
        controls.managedProperty().bind(controls.visibleProperty());
        var detail = new VBox(10, selection, controls);
        repair.getStyleClass().add("ops-primary");
        detail.getStyleClass().add("ops-detail");
        var bayList = OperationsView.section("Parking bays", table);
        var bayDetail = OperationsView.section("Selected bay", OperationsView.scroll(detail));
        bayDetail.setMinWidth(345);
        var split = new SplitPane(bayList, bayDetail);
        split.setDividerPositions(.55);
        setCenter(split);
        upcoming.setId("scheduled-device-faults"); upcoming.setPrefWidth(460); cancel.setId("cancel-device-fault");
        var bottom = new VBox(8, new HBox(10, previous, pager, next),
                new FlowPane(8, 8, new Label("Scheduled faults"), upcoming, cancel));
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
                    table.getItems().setAll(result.bays());
                    matching.setText(Long.toString(total));
                    restricted.setText(Long.toString(result.restricted()));
                    faulty.setText(Long.toString(result.faulty()));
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
        if (b == null) {
            selection.setText("Select a bay");
            history.clear();
            buttons();
            return;
        }
        selection.setText(b.spot());
        selectionTime.setText("Zone " + b.zone() + " · Run #" + b.run() + " · " + time(b.at()));
        badge(allocationStatus, b.access());
        badge(vehicleStatus, b.physical());
        badge(cameraStatus, b.cameraOk() ? "HEALTHY" : "FAULT");
        badge(sensorStatus, b.sensorOk() ? "HEALTHY" : "FAULT");
        state.setText(b.message());
        buttons();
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
        Component device = component.getValue(); DeviceOutcome result = outcome.getValue();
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
    private static TableColumn<Bay, String> column(String name, double width, Function<Bay, String> value) {
        var column = new TableColumn<Bay, String>(name);
        column.setPrefWidth(width);
        column.setSortable(false);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        return column;
    }

    private void statusColumn(String name, double width, Function<Bay, String> value) {
        var column = column(name, width, value);
        column.setCellFactory(ignored -> new TableCell<>() {
            private final Label status = new Label();

            @Override protected void updateItem(String text, boolean empty) {
                super.updateItem(text, empty);
                if (empty || text == null) {
                    setGraphic(null);
                } else {
                    badge(status, text);
                    setGraphic(status);
                }
            }
        });
        table.getColumns().add(column);
    }

    private static VBox metric(String title, Label value) {
        value.getStyleClass().add("ops-value");
        var card = new VBox(3, label(title, "muted"), value);
        card.getStyleClass().addAll("gate-section", "ops-metric");
        card.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(card, Priority.ALWAYS);
        return card;
    }

    private static VBox statusField(String title, Label status) {
        return new VBox(4, label(title, "muted"), status);
    }

    private static void badge(Label label, String text) {
        label.setText(text);
        label.getStyleClass().setAll("label", "gate-pill", switch (text) {
            case "FAULT", "DEVICE FAULT", "UNAUTHORIZED" -> "maintenance-badge-danger";
            case "READY TO REOPEN", "MANUAL CLOSURE", "UNAVAILABLE", "OVERTIME" -> "maintenance-badge-warning";
            case "HEALTHY", "OPEN", "AVAILABLE" -> "gate-status-confirmed";
            default -> "gate-status-neutral";
        });
    }

    private static Label label(String text, String style) { var l = new Label(text); l.getStyleClass().add(style); l.setWrapText(true); return l; }
    private static String key() { return UUID.randomUUID().toString(); }
    private static String time(long at) { return TIME.format(Instant.ofEpochSecond(at)); }
    private record FaultChoice(Fault fault) { @Override public String toString() { return "#" + fault.id() + " · " + time(fault.at()) + " · " + fault.spot() + " · " + fault.component(); } }
    @Override public void close() { closed = true; ++detailTicket; worker.shutdownNow(); }
}
