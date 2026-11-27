package org.example.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.function.Consumer;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.geometry.Insets;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Line;
import javafx.scene.shape.Polygon;
import javafx.scene.layout.VBox;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.persistence.SimulationView;

/** An airport schematic derived from the currently loaded terminal and zone layout. */
final class AirportMapPanel extends VBox {
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
    private static final PseudoClass WARNING = PseudoClass.getPseudoClass("warning");
    private static final PseudoClass RESTRICTED = PseudoClass.getPseudoClass("restricted");
    private final AirportConfiguration airport;
    private final Map<String, Label> terminals = new LinkedHashMap<>();
    private final Map<String, ZoneTile> tiles = new LinkedHashMap<>();
    private final Canvas road = new Canvas();
    private final Label exitGate = new Label("Exit  →");
    private SimulationView view;

    AirportMapPanel(AirportConfiguration airport, Consumer<String> chooseZone) {
        super(14);
        this.airport = airport;
        getStyleClass().add("airport-map");
        var terminalGrid = grid(Math.min(6, airport.terminals().size()));
        int index = 0;
        for (var terminal : airport.terminals().values()) {
            var label = new Label(terminal.terminalId());
            label.getStyleClass().add("terminal-chip");
            label.setAlignment(Pos.CENTER);
            label.setMaxWidth(Double.MAX_VALUE);
            var name = new Label(terminal.name());
            name.getStyleClass().add("caption");
            var footprint = new Polygon(0.0, 22.0, 17.0, 22.0, 17.0, 10.0, 30.0, 10.0,
                    30.0, 0.0, 70.0, 0.0, 70.0, 10.0, 83.0, 10.0, 83.0, 22.0, 100.0, 22.0,
                    100.0, 41.0, 69.0, 41.0, 69.0, 51.0, 31.0, 51.0, 31.0, 41.0, 0.0, 41.0);
            footprint.getStyleClass().add("terminal-footprint");
            var silhouette = new StackPane(footprint, label);
            silhouette.setAlignment(Pos.CENTER);
            var connection = new Line(0, 0, 0, 11);
            connection.getStyleClass().add("map-connection");
            VBox terminalCard = new VBox(5, silhouette, name, connection);
            terminalCard.setAlignment(Pos.CENTER);
            int columns = terminalGrid.getColumnConstraints().size();
            terminalGrid.add(terminalCard, index % columns, index / columns);
            terminals.put(terminal.terminalId(), label);
            index++;
        }
        Label concourse = new Label("Pedestrian access");
        concourse.setAlignment(Pos.CENTER);
        concourse.setMaxWidth(Double.MAX_VALUE);
        concourse.getStyleClass().add("concourse");

        var zoneGrid = grid(Math.min(5, airport.zones().size()));
        int columns = zoneGrid.getColumnConstraints().size();
        zoneGrid.setHgap(9);
        zoneGrid.setVgap(34);
        zoneGrid.setPadding(new Insets(32, 37, 37, 37));
        int position = 0;
        for (var zone : airport.zones().values()) {
            var id = new Label("Zone " + zone.zoneId());
            id.getStyleClass().add("zone-id");
            var percent = new Label("—");
            percent.getStyleClass().add("zone-percent");
            var details = new Label();
            details.getStyleClass().add("caption");
            var message = new Label();
            message.getStyleClass().add("zone-message");
            var bar = new ProgressBar(0);
            bar.setMaxWidth(Double.MAX_VALUE);
            var samples = new HBox(3);
            for (int n = 0; n < Math.min(8, zone.spotIds().size()); n++) {
                var bay = new Region();
                bay.getStyleClass().addAll("mini-bay", "free");
                samples.getChildren().add(bay);
            }
            var heading = new HBox(4, id, flexibleSpace(), percent);
            heading.setAlignment(Pos.CENTER_LEFT);
            var content = new VBox(5, heading, bar, details, samples, message);
            var button = new Button();
            button.getStyleClass().add("zone-tile");
            button.setGraphic(content);
            button.setMaxWidth(Double.MAX_VALUE);
            button.setMinWidth(0);
            button.setAccessibleText("Zone " + zone.zoneId());
            button.setOnAction(event -> chooseZone.accept(zone.zoneId()));
            zoneGrid.add(button, position % columns, position / columns);
            tiles.put(zone.zoneId(), new ZoneTile(button, percent, details, message, bar, samples));
            position++;
        }
        road.setManaged(false);
        road.setMouseTransparent(true);
        var grounds = new StackPane(road, zoneGrid);
        grounds.setAlignment(Pos.TOP_LEFT);
        grounds.getStyleClass().add("map-grounds");
        grounds.widthProperty().addListener((obs, old, width) -> {
            road.setWidth(width.doubleValue());
            drawRoad();
        });
        grounds.heightProperty().addListener((obs, old, height) -> {
            road.setHeight(height.doubleValue());
            drawRoad();
        });
        var entryGate = new Label("→  Entry");
        entryGate.getStyleClass().add("gate-label");
        exitGate.getStyleClass().addAll("gate-label", "exit-gate");
        var gates = new HBox(10, entryGate, flexibleSpace(), exitGate);
        getChildren().addAll(terminalGrid, concourse, grounds, gates);
    }

    void update(Map<String, AirportDashboard.Occupancy> counts, String selectedZone, SimulationView view) {
        this.view = view;
        exitGate.setText(String.format("Exit  →  %,d en route", view.exitFlow().enRoute().size()));
        var selected = airport.zones().get(selectedZone);
        terminals.forEach((id, label) -> label.pseudoClassStateChanged(SELECTED,
                selected != null && selected.terminalIds().contains(id)));
        counts.forEach((id, count) -> {
            ZoneTile tile = tiles.get(id);
            tile.percent().setText(count.percent() + "%");
            tile.bar().setProgress(count.ratio());
            tile.details().setText(String.format("%,d / %,d parked", count.parked(), count.capacity()));
            boolean restricted = count.atLeast(airport.settings().allocationStopPercent());
            boolean warning = !restricted && count.atLeast(airport.settings().occupancyWarningPercent());
            tile.message().setText(restricted ? "Restricted" : warning ? "Warning" : "Open");
            var spotIds = airport.zones().get(id).spotIds();
            for (int i = 0; i < tile.samples().getChildren().size(); i++) {
                int sampleIndex = i * spotIds.size() / tile.samples().getChildren().size();
                SpotStatus status = view.states().getOrDefault(spotIds.get(sampleIndex), SpotStatus.UNAVAILABLE);
                tile.samples().getChildren().get(i).getStyleClass().setAll("mini-bay", switch (status) {
                    case AVAILABLE -> "free";
                    case PENDING -> "reserved";
                    case OCCUPIED -> "parked";
                    case UNAVAILABLE -> "unavailable";
                });
            }
            tile.button().pseudoClassStateChanged(SELECTED, id.equals(selectedZone));
            tile.button().pseudoClassStateChanged(WARNING, warning);
            tile.button().pseudoClassStateChanged(RESTRICTED, restricted);
        });
        drawRoad();
    }

    private void drawRoad() {
        double width = road.getWidth();
        double height = road.getHeight();
        if (width < 100 || height < 65) {
            return;
        }
        var g = road.getGraphicsContext2D();
        g.clearRect(0, 0, width, height);
        g.setFill(Color.web("#e8f1ea"));
        g.fillRoundRect(0, 0, width, height, 42, 42);
        g.setStroke(Color.web("#aebdca"));
        g.setLineWidth(18);
        g.strokeRoundRect(16, 15, width - 32, height - 32, 35, 35);
        if (tiles.size() > 5) {
            g.strokeLine(18, height / 2 - 2, width - 18, height / 2 - 2);
        }
        g.setStroke(Color.WHITE);
        g.setLineWidth(1.6);
        g.setLineDashes(10, 6);
        g.strokeRoundRect(16, 15, width - 32, height - 32, 35, 35);
        if (tiles.size() > 5) {
            g.strokeLine(18, height / 2 - 2, width - 18, height / 2 - 2);
        }
        g.setLineDashes();
        double bottom = height - 17;
        g.setStroke(Color.web("#466772"));
        g.setLineWidth(2);
        for (int i = 1; i < 4; i++) {
            double x = width * i / 4;
            g.strokeLine(x - 5, bottom - 4, x + 1, bottom);
            g.strokeLine(x + 1, bottom, x - 5, bottom + 4);
        }
        if (view == null || view.shownAt() == null) {
            return;
        }
        List<SimulationView.Departure> leaving = view.exitFlow().enRoute();
        for (var departure : leaving.stream().limit(14).toList()) {
            double x = width * 0.20 + departure.progress(view.shownAt()) * (width * 0.75 - 24);
            g.setFill(Color.web("#126e64"));
            g.fillRoundRect(x - 9, bottom - 5, 18, 10, 4, 4);
            g.setFill(Color.WHITE);
            g.fillRoundRect(x + 2, bottom - 3, 4, 6, 2, 2);
        }
    }

    private static Region flexibleSpace() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private static GridPane grid(int columns) {
        var grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(12);
        for (int index = 0; index < columns; index++) {
            var sizing = new ColumnConstraints();
            sizing.setPercentWidth(100.0 / columns);
            sizing.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().add(sizing);
        }
        return grid;
    }

    private record ZoneTile(Button button, Label percent, Label details, Label message, ProgressBar bar,
            HBox samples) {
    }
}
