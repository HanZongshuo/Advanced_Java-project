/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.ui;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.example.persistence.SimulationView.Departure;
import org.example.persistence.SimulationView.ExitFlow;
import org.example.persistence.SimulationView.ExitStage;

final class DeparturePanel extends VBox {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);

    private final TableView<Departure> departures = new TableView<>();
    private final Label driving = label("0", "ops-value");
    private final Label waiting = label("0", "ops-value");
    private final Label exited = label("0", "ops-value");
    private final Label plate = label("Select a vehicle", "gate-subject");
    private final Label reason = label("", "ops-feedback");
    private final Label bayTime = label("", "gate-leg-note");
    private final Label gateTime = label("", "gate-leg-note");
    private final Label exitTime = label("", "gate-leg-note");
    private final ProgressBar progress = new ProgressBar();
    private final Button payment = new Button("Open settlement");
    private Long clock;

    DeparturePanel(Consumer<Long> openSettlement) {
        super(12);
        setId("departures-panel");
        getStyleClass().add("ops-page");
        var stats = new HBox(10, metric("Driving to exit", driving), metric("Waiting at exit", waiting),
                metric("Exited this run", exited));
        departures.setPlaceholder(new Label("Vehicles appear here after leaving a parking bay."));
        departures.getStyleClass().add("gate-table");
        departures.setId("exit-journeys");
        departures.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        column("Plate", 130, Departure::plate);
        column("From bay", 96, Departure::spotId);
        var stageColumn = new TableColumn<Departure, ExitStage>("Stage");
        stageColumn.setPrefWidth(145);
        stageColumn.setSortable(false);
        stageColumn.setReorderable(false);
        stageColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().stage()));
        stageColumn.setCellFactory(column -> new TableCell<>() {
            private final Label badge = new Label();

            @Override protected void updateItem(ExitStage stage, boolean empty) {
                super.updateItem(stage, empty);
                setGraphic(empty || stage == null ? null : badge);
                if (!empty && stage != null) {
                    badge.setText(stage.label());
                    badge.getStyleClass().setAll("label", "gate-pill", switch (stage) {
                        case DRIVING -> "gate-status-preview";
                        case WAITING -> "ops-exit-waiting";
                        case EXITED -> "gate-status-confirmed";
                    });
                }
            }
        });
        departures.getColumns().add(stageColumn);
        column("Exit UTC", 90, d -> time(d.exitAt()));
        departures.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> show(selected));
        var list = OperationsView.section("Exit activity", departures);
        list.setPrefWidth(475);
        HBox.setHgrow(list, Priority.ALWAYS);

        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setId("exit-progress");
        var stages = new HBox(8, stage("Left bay", bayTime, "drive"), stage("At exit", gateTime, "park"),
                stage("Passed", exitTime, "walk"));
        payment.setVisible(false);
        payment.managedProperty().bind(payment.visibleProperty());
        payment.getStyleClass().add("ops-primary");
        payment.setOnAction(event -> {
            var selected = departures.getSelectionModel().getSelectedItem();
            if (selected != null && selected.stage() == ExitStage.WAITING) openSettlement.accept(selected.sessionId());
        });
        var detailBody = new VBox(14, plate, stages, progress, reason, payment);
        detailBody.getStyleClass().add("ops-detail");
        var detail = OperationsView.section("Selected departure", detailBody);
        detail.setPrefWidth(520);
        detail.setMinWidth(360);
        HBox.setHgrow(detail, Priority.ALWAYS);
        var body = new HBox(14, list, detail);
        VBox.setVgrow(body, Priority.ALWAYS);
        getChildren().addAll(label("Gate departures", "gate-page-title"), stats, body);
        show(null);
    }

    void update(ExitFlow flow, Long at) {
        clock = at;
        driving.setText(Integer.toString(flow.enRoute().size()));
        waiting.setText(Integer.toString(flow.waiting().size()));
        exited.setText(Integer.toString(flow.exited()));
        var selected = departures.getSelectionModel().getSelectedItem();
        var rows = new ArrayList<Departure>();
        rows.addAll(flow.waiting());
        rows.addAll(flow.enRoute());
        rows.addAll(flow.recent());
        if (!departures.getItems().equals(rows)) departures.getItems().setAll(rows);
        var current = selected == null ? null : rows.stream()
                .filter(row -> row.sessionId() == selected.sessionId()).findFirst().orElse(null);
        if (current == null && !rows.isEmpty()) current = rows.getFirst();
        if (current == null) departures.getSelectionModel().clearSelection();
        else departures.getSelectionModel().select(current);
        show(current);
    }

    private void show(Departure departure) {
        payment.setVisible(departure != null && departure.stage() == ExitStage.WAITING);
        progress.setVisible(departure != null && departure.stage() == ExitStage.DRIVING);
        progress.setManaged(progress.isVisible());
        if (departure == null) {
            plate.setText("Select a vehicle");
            bayTime.setText("—");
            gateTime.setText("—");
            exitTime.setText("—");
            reason.setText("");
            return;
        }
        plate.setText(departure.plate());
        bayTime.setText(departure.spotId() + "\n" + time(departure.leftSpotAt()) + " UTC");
        gateTime.setText(departure.stage() == ExitStage.DRIVING ? "ETA " + time(departure.exitAt()) + " UTC"
                : departure.gateArrivedAt() == null ? "—"
                : departure.gate() + "\n" + time(departure.gateArrivedAt()) + " UTC");
        exitTime.setText(departure.stage() == ExitStage.EXITED ? time(departure.exitAt()) + " UTC" : "Pending");
        switch (departure.stage()) {
            case DRIVING -> {
                progress.setProgress(departure.progress(clock == null ? departure.leftSpotAt() : clock));
                reason.setText("Driving from the bay to the exit.");
            }
            case WAITING -> reason.setText(departure.reason() == null ? "Waiting for exit clearance." : departure.reason());
            case EXITED -> reason.setText("Exit passage recorded.");
        }
    }

    private void column(String title, int width, Function<Departure, String> value) {
        var column = new TableColumn<Departure, String>(title);
        column.setPrefWidth(width);
        column.setSortable(false);
        column.setReorderable(false);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        departures.getColumns().add(column);
    }

    private static Node metric(String title, Label value) {
        var card = new VBox(3, label(title, "muted"), value);
        card.setMaxWidth(Double.MAX_VALUE);
        card.getStyleClass().addAll("gate-section", "ops-metric");
        HBox.setHgrow(card, Priority.ALWAYS);
        return card;
    }

    private static Node stage(String title, Label value, String style) {
        var card = new VBox(4, label(title, "gate-leg-title"), value);
        card.setAlignment(Pos.TOP_LEFT);
        card.setMaxWidth(Double.MAX_VALUE);
        card.getStyleClass().addAll("gate-leg", "gate-leg-" + style);
        HBox.setHgrow(card, Priority.ALWAYS);
        return card;
    }

    private static Label label(String text, String css) {
        var label = new Label(text);
        label.getStyleClass().add(css);
        label.setWrapText(true);
        return label;
    }

    private static String time(long timestamp) {
        return TIME.format(Instant.ofEpochSecond(timestamp));
    }
}
