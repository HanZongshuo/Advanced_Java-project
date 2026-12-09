/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.example.model.AirportConfiguration;
import org.example.simulation.ScenarioSettings;

final class ScenarioPanel extends ScrollPane {
    private final TextField min = new TextField();
    private final TextField max = new TextField();
    private final TextField capacity = new TextField();
    private final Map<String, TextField> zones = new LinkedHashMap<>();
    private final List<List<TextField>> stays = new ArrayList<>();
    private final TextField wrong = new TextField();
    private final TextField entry = new TextField();
    private final TextField exit = new TextField();
    private final TextField overstay = new TextField();
    private final Label message = new Label();
    private final Button save = new Button("Save settings");
    private final Button start = new Button("Start new run");
    private boolean loaded;

    ScenarioPanel(AirportConfiguration airport, BiConsumer<ScenarioSettings, Boolean> submit) {
        setId("scenario-panel");
        setFitToWidth(true);
        var note = new Label("Settings apply to new runs. Starting a new run archives the current run for replay.");
        note.setWrapText(true);
        var traffic = grid();
        add(traffic, 0, "Minimum arrival interval (seconds)", min);
        add(traffic, 1, "Maximum arrival interval (seconds)", max);
        add(traffic, 2, "Concurrent ordinary admission limit", capacity);
        var preferences = grid();
        for (String zone : airport.zones().keySet()) {
            var field = new TextField();
            add(preferences, zones.size(), "Zone " + zone, field);
            zones.put(zone, field);
        }
        var durations = grid();
        durations.addRow(0, new Label("Band"), new Label("Weight"), new Label("Min minutes"), new Label("Max minutes"));
        for (String name : ScenarioSettings.STAY_NAMES) {
            List<TextField> fields = List.of(field(), field(), field());
            durations.addRow(stays.size() + 1, new Label(name), fields.get(0), fields.get(1), fields.get(2));
            stays.add(fields);
        }
        var anomalies = grid();
        add(anomalies, 0, "Wrong parking (%)", wrong);
        add(anomalies, 1, "Arrival at bay delayed (%)", entry);
        add(anomalies, 2, "Exit delayed (%)", exit);
        add(anomalies, 3, "Overstay (%)", overstay);

        message.setWrapText(true);
        min.setId("scenario-min-arrival");
        save.setId("scenario-save");
        start.setId("scenario-start");
        start.getStyleClass().add("primary-button");
        save.setOnAction(event -> submit(submit, false));
        start.setOnAction(event -> submit(submit, true));
        save.setDisable(true);
        start.setDisable(true);
        var sections = new HBox(16,
                new VBox(14, section("Traffic", traffic), section("Zone preference weights", preferences)),
                new VBox(14, section("Declared parking duration", durations), section("Anomaly probabilities", anomalies)));
        var title = new Label("User settings");
        title.getStyleClass().add("section-title");
        var layout = new VBox(14, title, note, new HBox(8, save, start), message, sections);
        layout.setPadding(new Insets(18));
        setContent(layout);
    }

    boolean loaded() { return loaded; }

    void load(ScenarioSettings settings) {
        put(min, settings.minArrival());
        put(max, settings.maxArrival());
        put(capacity, settings.maxConcurrent());
        zones.forEach((zone, field) -> put(field, settings.zones().get(zone)));
        for (int i = 0; i < stays.size(); i++) {
            var value = settings.stays().get(i);
            put(stays.get(i).get(0), value.weight());
            put(stays.get(i).get(1), value.minMinutes());
            put(stays.get(i).get(2), value.maxMinutes());
        }
        put(wrong, settings.wrongParking());
        put(entry, settings.entryDelay());
        put(exit, settings.exitDelay());
        put(overstay, settings.overstay());
        loaded = true;
        ready("");
    }

    void ready(String text) {
        message.setText(text);
        save.setDisable(!loaded);
        start.setDisable(!loaded);
    }

    private void submit(BiConsumer<ScenarioSettings, Boolean> callback, boolean newRun) {
        try {
            var weights = new LinkedHashMap<String, Integer>();
            zones.forEach((zone, field) -> weights.put(zone, number(field)));
            var bands = stays.stream().map(row -> new ScenarioSettings.Stay(number(row.get(0)),
                    number(row.get(1)), number(row.get(2)))).toList();
            var settings = new ScenarioSettings(number(min), number(max), number(capacity), weights, bands,
                    number(wrong), number(entry), number(exit), number(overstay));
            save.setDisable(true);
            start.setDisable(true);
            message.setText(newRun ? "Preparing the new run…" : "Saving…");
            callback.accept(settings, newRun);
        } catch (IllegalArgumentException error) {
            ready(error instanceof NumberFormatException ? "Enter whole numbers in every field." : error.getMessage());
        }
    }

    private static int number(TextField field) { return Integer.parseInt(field.getText().strip()); }
    private static void put(TextField field, int value) { field.setText(Integer.toString(value)); }

    private static TextField field() {
        var field = new TextField();
        field.setPrefColumnCount(6);
        return field;
    }

    private static GridPane grid() {
        var grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(7);
        return grid;
    }

    private static void add(GridPane grid, int row, String caption, TextField field) {
        field.setPrefColumnCount(7);
        grid.addRow(row, new Label(caption), field);
    }

    private static VBox section(String name, GridPane grid) {
        var title = new Label(name);
        title.getStyleClass().add("section-title");
        var card = new VBox(10, title, grid);
        card.getStyleClass().add("card");
        return card;
    }
}
