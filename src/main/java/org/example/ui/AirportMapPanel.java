/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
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
import javafx.scene.control.Tooltip;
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
import javafx.util.Duration;
import org.example.model.AirportConfiguration;
import org.example.persistence.SimulationView;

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
        super(9);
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
            VBox terminalCard = new VBox(3, silhouette, name, connection);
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
        zoneGrid.setVgap(27);
        zoneGrid.setPadding(new Insets(25, 31, 29, 31));
        int position = 0;
        for (var zone : airport.zones().values()) {
            var id = new Label("Zone " + zone.zoneId());
            id.getStyleClass().add("zone-id");
            var message = new Label();
            message.getStyleClass().add("zone-message");
            var bar = new ProgressBar(0);
            bar.setMaxWidth(Double.MAX_VALUE);
            var content = new VBox(5, id, bar, message);
            var button = new Button();
            button.getStyleClass().add("zone-tile");
            button.setGraphic(content);
            button.setMaxWidth(Double.MAX_VALUE);
            button.setMinWidth(0);
            button.setAccessibleText("Zone " + zone.zoneId());
            var details = new Tooltip();
            details.setShowDelay(Duration.millis(250));
            button.setTooltip(details);
            button.setOnAction(event -> chooseZone.accept(zone.zoneId()));
            zoneGrid.add(button, position % columns, position / columns);
            tiles.put(zone.zoneId(), new ZoneTile(button, message, bar));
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
        exitGate.setText(String.format("Exit  →  %,d driving · %,d waiting",
                view.exitFlow().enRoute().size(), view.exitFlow().waiting().size()));
        var selected = airport.zones().get(selectedZone);
        terminals.forEach((id, label) -> label.pseudoClassStateChanged(SELECTED,
                selected != null && selected.terminalIds().contains(id)));
        counts.forEach((id, count) -> {
            ZoneTile tile = tiles.get(id);
            tile.bar().setProgress(count.ratio());
            String details = String.format("%,d / %,d parked%n%,d arriving · %,d booked · %,d unavailable",
                    count.parked(), count.capacity(), count.reserved(), count.booked(), count.unavailable());
            tile.button().getTooltip().setText(details);
            tile.button().setAccessibleHelp(details);
            boolean restricted = count.atLeast(airport.settings().allocationStopPercent());
            boolean warning = !restricted && count.atLeast(airport.settings().occupancyWarningPercent());
            tile.message().setText(count.percent() + "% · " + (restricted ? "Restricted" : warning ? "Warning" : "Open"));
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
            double x = width * 0.20 + departure.progress(view.shownAt()) * (width * 0.62 - 24);
            g.setFill(Color.web("#126e64"));
            g.fillRoundRect(x - 9, bottom - 5, 18, 10, 4, 4);
            g.setFill(Color.WHITE);
            g.fillRoundRect(x + 2, bottom - 3, 4, 6, 2, 2);
        }
        int waiting = Math.min(4, view.exitFlow().waiting().size());
        for (int index = 0; index < waiting; index++) {
            double x = width - 25 - index * 21;
            g.setFill(Color.web("#c66c0b"));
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

    private record ZoneTile(Button button, Label message, ProgressBar bar) {
    }
}
