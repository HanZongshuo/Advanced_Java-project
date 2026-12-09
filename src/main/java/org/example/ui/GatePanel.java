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
import java.util.function.Function;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.example.model.AirportConfiguration;
import org.example.simulation.GateForecast;
import org.example.simulation.GateForecast.Vehicle;
import org.example.simulation.GateForecast.Walk;

final class GatePanel extends VBox {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);
    private final ChoiceBox<Integer> window = new ChoiceBox<>();
    private final TableView<Vehicle> vehicles = new TableView<>();
    private final TableView<Walk> pedestrians = new TableView<>();
    private final Label vehicleEmpty = new Label("No vehicles in this time window");
    private final Label pedestrianEmpty = new Label("No pedestrian groups in this time window");
    private final Label detailTitle = new Label("Selected vehicle");
    private final Label subject = new Label();
    private final Label path = new Label();
    private final VBox reassignment = new VBox(2);
    private final Label terminal = new Label();
    private final Label eta = new Label();
    private final Label etaTitle = new Label("ETA at bay (UTC)");
    private final Label detailStatus = new Label();
    private final GateRouteMap map;
    private final javafx.scene.shape.SVGPath icon = new javafx.scene.shape.SVGPath();
    private static final String CAR_ICON = "M2 11 L5 4 H19 L22 11 V19 H19 V16 H5 V19 H2 Z M2 11 H22 M6 13 H8 M16 13 H18";
    private boolean refreshing;

    GatePanel(AirportConfiguration airport, Runnable refresh) {
        super(14);
        getStyleClass().add("gate-page");
        setId("gate-panel");
        map = new GateRouteMap(airport);
        window.getItems().setAll(5, 15, 30);
        window.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(Integer value) { return value == null ? "" : "Next " + value + " min"; }
            @Override public Integer fromString(String value) { throw new UnsupportedOperationException(); }
        });
        window.setValue(15);
        window.valueProperty().addListener((obs, old, value) -> refresh.run());
        var title = new Label("Gate arrivals");
        title.getStyleClass().add("gate-page-title");
        var heading = new HBox(18, title, window);
        heading.setAlignment(Pos.CENTER_LEFT);
        getChildren().add(heading);

        tableStyle(vehicles, "gate-vehicles", vehicleEmpty);
        addColumn(vehicles, "Planned (UTC)", 95, v -> time(v.at()));
        addColumn(vehicles, "Plate", 105, Vehicle::plate);
        addColumn(vehicles, "Entry gate", 75, Vehicle::gate);
        var bayColumn = addColumn(vehicles, "Suggested bay", 160,
                v -> v.previous() != null ? bayText(v.previous().zone(), v.previous().id()) + " → " + currentBay(v)
                        : v.bay() == null ? "—" : currentBay(v));
        bayColumn.setCellFactory(column -> new TableCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                var row = getIndex() >= 0 && getIndex() < vehicles.getItems().size()
                        ? vehicles.getItems().get(getIndex()) : null;
                boolean changed = !empty && row != null && row.previous() != null;
                setText(empty || changed ? null : row != null && row.bay() == null ? "—" : value);
                setGraphic(changed ? new VBox(0, previousBay(row), updatedBay(row)) : null);
            }
        });
        var statusColumn = addColumn(vehicles, "Status", 126, v -> v.status().label());
        statusColumn.setCellFactory(column -> new TableCell<>() {
            private final Label pill = new Label();
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setGraphic(empty ? null : pill);
                if (!empty) {
                    pill.setText(value);
                    String style = switch (value) {
                        case "Preview" -> "preview";
                        case "Booked", "Rerouted" -> "confirmed";
                        default -> "neutral";
                    };
                    pill.getStyleClass().setAll("label", "gate-pill", "gate-status-" + style);
                }
            }
        });
        tableStyle(pedestrians, "gate-pedestrians", pedestrianEmpty);
        addColumn(pedestrians, "ETA (UTC)", 95, w -> time(w.at()));
        addColumn(pedestrians, "Group", 85, w -> w.people() + (w.people() == 1 ? " person" : " people"));
        addColumn(pedestrians, "Destination", 120, w -> w.terminal() + " · " + w.flight());
        addColumn(pedestrians, "Route", 120, w -> "Walkway " + w.zone());
        vehicles.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> {
            if (!refreshing && selected != null) {
                pedestrians.getSelectionModel().clearSelection();
                showVehicle(selected);
            }
        });
        pedestrians.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> {
            if (!refreshing && selected != null) {
                vehicles.getSelectionModel().clearSelection();
                showWalk(selected);
            }
        });
        var vehicleCard = section(new Label("Upcoming vehicles"), vehicles);
        var walkCard = section(new Label("Upcoming pedestrians"), pedestrians);
        var lists = new VBox(14, vehicleCard, walkCard);
        VBox.setVgrow(vehicleCard, Priority.ALWAYS);
        VBox.setVgrow(walkCard, Priority.ALWAYS);

        subject.getStyleClass().add("gate-subject");
        subject.setId("gate-subject");
        path.getStyleClass().add("gate-path");
        path.setWrapText(true);
        etaTitle.getStyleClass().add("muted");
        var terminalTitle = new Label("Terminal");
        terminalTitle.getStyleClass().add("muted");
        terminal.getStyleClass().add("gate-detail-value");
        eta.getStyleClass().add("gate-detail-value");
        var divider = new HBox(32, new VBox(3, terminalTitle, terminal), new VBox(3, etaTitle, eta));
        divider.getStyleClass().add("gate-metadata");
        detailStatus.getStyleClass().add("gate-status");
        detailStatus.setWrapText(true);
        detailStatus.setMaxWidth(Double.MAX_VALUE);
        icon.setContent(CAR_ICON);
        icon.getStyleClass().add("gate-detail-icon");
        var iconFrame = new javafx.scene.layout.StackPane(icon);
        iconFrame.getStyleClass().add("gate-icon-frame");
        var detailHeader = new HBox(12, iconFrame, new VBox(3, subject, path));
        detailHeader.setAlignment(Pos.CENTER_LEFT);
        var details = new VBox(9, detailHeader, reassignment, divider, map, detailStatus);
        details.getStyleClass().add("gate-details");
        VBox.setVgrow(map, Priority.ALWAYS);
        var columns = new GridPane();
        columns.setHgap(15);
        columns.getColumnConstraints().addAll(column(60), column(40));
        columns.add(lists, 0, 0);
        columns.add(section(detailTitle, details), 1, 0);
        GridPane.setVgrow(lists, Priority.ALWAYS);
        VBox.setVgrow(columns, Priority.ALWAYS);
        getChildren().add(columns);
        reassignment.setId("gate-reassignment");
        reassignment.managedProperty().bind(reassignment.visibleProperty());
        update(GateForecast.Snapshot.EMPTY);
    }

    int windowMinutes() {
        return window.getValue();
    }

    void update(GateForecast.Snapshot view) {
        String message = "Use Play or Step to start the simulation";
        vehicleEmpty.setText(view.clock() == null ? message : "No vehicles in this time window");
        pedestrianEmpty.setText(view.clock() == null ? message : "No pedestrian groups in this time window");
        var selectedCar = vehicles.getSelectionModel().getSelectedItem();
        var selectedWalk = pedestrians.getSelectionModel().getSelectedItem();
        refreshing = true;
        if (!vehicles.getItems().equals(view.vehicles())) vehicles.getItems().setAll(view.vehicles());
        if (!pedestrians.getItems().equals(view.walks())) pedestrians.getItems().setAll(view.walks());
        var car = selectedCar == null ? null : view.vehicles().stream()
                .filter(value -> value.number() == selectedCar.number()).findFirst().orElse(null);
        var walk = selectedWalk == null ? null : view.walks().stream()
                .filter(value -> value.number() == selectedWalk.number()).findFirst().orElse(null);
        if (car == null && walk == null) {
            car = view.vehicles().isEmpty() ? null : view.vehicles().getFirst();
            if (car == null && !view.walks().isEmpty()) walk = view.walks().getFirst();
        }
        if (car != null) {
            pedestrians.getSelectionModel().clearSelection();
            vehicles.getSelectionModel().select(car);
            showVehicle(car);
        } else if (walk != null) {
            vehicles.getSelectionModel().clearSelection();
            pedestrians.getSelectionModel().select(walk);
            showWalk(walk);
        } else {
            detailTitle.setText("Arrival details");
            icon.setContent(CAR_ICON);
            subject.setText("Select a vehicle or group");
            path.setText("");
            reassignment.setVisible(false);
            terminal.setText("—");
            etaTitle.setText("ETA at bay (UTC)");
            eta.setText("—");
            setStatus(view.clock() == null ? message : "No upcoming arrivals to show", "neutral");
            map.select(null, null, null);
        }
        refreshing = false;
    }

    private void showVehicle(Vehicle vehicle) {
        detailTitle.setText("Selected vehicle");
        icon.setContent(CAR_ICON);
        subject.setText(vehicle.plate());
        path.setText(vehicle.gate() + (vehicle.bay() == null ? "" : " → Zone " + vehicle.zone() + " → " + vehicle.bay()));
        reassignment.setVisible(vehicle.previous() != null);
        if (vehicle.previous() != null) {
            reassignment.getChildren().setAll(previousBay(vehicle), updatedBay(vehicle));
        }
        terminal.setText(vehicle.terminal());
        etaTitle.setText("ETA at bay (UTC)");
        eta.setText(vehicle.atBay() == null ? "—" : time(vehicle.atBay()));
        map.select(vehicle.gate(), vehicle.zone(), vehicle.terminal());
        switch (vehicle.status()) {
            case PREVIEW -> setStatus("Preview · confirmed at arrival", "preview");
            case BOOKED -> setStatus("Booked · space held for this vehicle", "confirmed");
            case REROUTED -> setStatus("Lane closure · alternative preview, confirmed at arrival", "preview");
            case RECHECK -> setStatus(vehicle.previous() == null ? "Recheck at entry · assignment pending"
                    : "Lane closure · no suitable alternative yet", "neutral");
        }
    }

    private void showWalk(Walk walk) {
        detailTitle.setText("Selected pedestrian group");
        reassignment.setVisible(false);
        icon.setContent("M13 5 A2 2 0 1 1 12.99 5 M8 12 L11 8 L14 9 L17 13 H20 M11 8 L10 15 L14 17 L16 22 M10 15 L8 20 L5 22");
        subject.setText(walk.people() + (walk.people() == 1 ? " person" : " people"));
        path.setText(walk.bay() + " → Walkway " + walk.zone() + " → " + walk.terminal());
        terminal.setText(walk.terminal() + " · " + walk.flight());
        etaTitle.setText("ETA at terminal (UTC)");
        eta.setText(time(walk.at()));
        map.select(null, walk.zone(), walk.terminal());
        setStatus("Walking distance · " + walk.distance() + " m", "confirmed");
    }

    private static String bayText(String zone, String spot) {
        return "Zone " + zone + " · " + spot;
    }

    private static String currentBay(Vehicle row) {
        return row.bay() == null ? "No alternative" : bayText(row.zone(), row.bay());
    }

    private static Label previousBay(Vehicle row) {
        var label = new Label(bayText(row.previous().zone(), row.previous().id()));
        label.getStyleClass().add("gate-bay-before");
        return label;
    }

    private static Label updatedBay(Vehicle row) {
        var label = new Label("→ " + currentBay(row));
        label.getStyleClass().add(row.bay() == null ? "gate-bay-before" : "gate-bay-after");
        return label;
    }

    private void setStatus(String text, String style) {
        detailStatus.setText(text);
        detailStatus.getStyleClass().setAll("label", "gate-status", "gate-status-" + style);
    }

    private static ColumnConstraints column(double percent) {
        var value = new ColumnConstraints();
        value.setPercentWidth(percent);
        return value;
    }

    private static VBox section(Label title, Node content) {
        title.getStyleClass().add("gate-section-title");
        title.setMaxWidth(Double.MAX_VALUE);
        var card = new VBox(title, content);
        card.getStyleClass().add("gate-section");
        VBox.setVgrow(content, Priority.ALWAYS);
        return card;
    }

    private static <T> void tableStyle(TableView<T> table, String id, Label empty) {
        table.setId(id);
        table.setPlaceholder(empty);
        table.getStyleClass().add("gate-table");
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setFixedCellSize(37);
        table.setMinHeight(155);
        table.setPrefHeight(235);
    }

    private static <T> TableColumn<T, String> addColumn(TableView<T> table, String title, int width, Function<T, String> text) {
        var column = new TableColumn<T, String>(title);
        column.setPrefWidth(width);
        column.setReorderable(false);
        column.setSortable(false);
        column.setCellValueFactory(row -> new ReadOnlyStringWrapper(text.apply(row.getValue())));
        table.getColumns().add(column);
        return column;
    }

    private static String time(long seconds) {
        return TIME.format(Instant.ofEpochSecond(seconds));
    }
}
