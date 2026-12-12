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
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.example.model.AirportConfiguration;
import org.example.simulation.ScenarioSettings;

final class ScenarioPanel extends BorderPane {
    private static final double TWO_COLUMN_WIDTH = 900;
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
    private final MenuButton more = new MenuButton("More");
    private final Button start = new Button("Start new run");
    private boolean loaded;

    ScenarioPanel(AirportConfiguration airport, BiConsumer<ScenarioSettings, Boolean> submit) {
        setId("scenario-panel");
        getStyleClass().addAll("ops-page", "scenario-page");

        var title = label("User settings", "gate-page-title");
        var note = label("Settings apply to the next run. Previous runs remain available in Replay.", "muted");
        var heading = new VBox(5, title, note);
        BorderPane.setMargin(heading, new Insets(0, 0, 14, 0));
        setTop(heading);

        var traffic = grid(68, 32);
        add(traffic, 0, "Minimum interval (sec)", min);
        add(traffic, 1, "Maximum interval (sec)", max);
        add(traffic, 2, "Max. concurrent ordinary users", capacity);

        var preferences = grid(20, 20, 20, 20, 20);
        for (String zone : airport.zones().keySet()) {
            var field = new TextField();
            String name = "Zone " + zone;
            var caption = label(name, "scenario-field-label");
            configure(field, caption, name + " weight");
            var choice = new VBox(4, caption, field);
            preferences.add(choice, zones.size() % 5, zones.size() / 5);
            zones.put(zone, field);
        }

        var durations = grid(24, 20, 28, 28);
        durations.addRow(0, label("Stay", "scenario-field-label"), label("Weight", "scenario-field-label"),
                label("Min (min)", "scenario-field-label"), label("Max (min)", "scenario-field-label"));
        for (String name : ScenarioSettings.STAY_NAMES) {
            var fields = List.of(new TextField(), new TextField(), new TextField());
            configure(fields.get(0), null, name + " stay weight");
            configure(fields.get(1), null, name + " stay minimum minutes");
            configure(fields.get(2), null, name + " stay maximum minutes");
            durations.addRow(stays.size() + 1, new Label(name), fields.get(0), fields.get(1), fields.get(2));
            stays.add(fields);
        }

        var anomalies = grid(68, 32);
        add(anomalies, 0, "Wrong parking (%)", wrong);
        add(anomalies, 1, "Delayed arrival at bay (%)", entry);
        add(anomalies, 2, "Delayed exit (%)", exit);
        add(anomalies, 3, "Overstay (%)", overstay);

        var arrivalSettings = new VBox(14, section("Arrival traffic", null, traffic),
                section("Zone preferences", "Higher weights make a zone more likely to be preferred.", preferences));
        var parkingSettings = new VBox(14,
                section("Parking duration", "Weights control how often each stay range is selected.", durations),
                section("Anomaly probabilities", null, anomalies));
        var form = new GridPane();
        form.setId("scenario-sections");
        form.setHgap(14);
        form.setVgap(14);
        form.getStyleClass().add("scenario-form");
        form.addRow(0, arrivalSettings, parkingSettings);
        layoutColumns(form, parkingSettings, false);
        var scroll = new ScrollPane(form);
        scroll.getStyleClass().add("scenario-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.viewportBoundsProperty().addListener((obs, old, bounds) -> {
            boolean wide = bounds.getWidth() >= TWO_COLUMN_WIDTH;
            if (form.getColumnConstraints().size() != (wide ? 2 : 1)) {
                layoutColumns(form, parkingSettings, wide);
            }
        });
        setCenter(scroll);

        message.setId("scenario-message");
        message.getStyleClass().add("ops-feedback");
        message.setWrapText(true);
        message.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(message, Priority.ALWAYS);
        min.setId("scenario-min-arrival");
        var save = new MenuItem("Save settings");
        save.setId("scenario-save");
        more.setId("scenario-more");
        more.getItems().add(save);
        start.setId("scenario-start");
        start.getStyleClass().add("ops-primary");
        save.setOnAction(event -> submit(submit, false));
        start.setOnAction(event -> submit(submit, true));
        more.setDisable(true);
        start.setDisable(true);
        var actions = new HBox(9, more, start);
        var footer = new HBox(12, message, actions);
        footer.setAlignment(Pos.CENTER_RIGHT);
        footer.getStyleClass().add("scenario-actions");
        BorderPane.setMargin(footer, new Insets(12, 0, 0, 0));
        setBottom(footer);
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
        more.setDisable(!loaded);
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
            more.setDisable(true);
            start.setDisable(true);
            message.setText(newRun ? "Preparing the new run…" : "Saving…");
            callback.accept(settings, newRun);
        } catch (IllegalArgumentException error) {
            ready(error instanceof NumberFormatException ? "Enter whole numbers in every field." : error.getMessage());
        }
    }

    private static int number(TextField field) { return Integer.parseInt(field.getText().strip()); }
    private static void put(TextField field, int value) { field.setText(Integer.toString(value)); }

    private static GridPane grid(double... percentages) {
        var grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        for (double percentage : percentages) {
            var column = new ColumnConstraints();
            column.setPercentWidth(percentage);
            grid.getColumnConstraints().add(column);
        }
        return grid;
    }

    private static void add(GridPane grid, int row, String name, TextField field) {
        var caption = label(name, "scenario-field-label");
        configure(field, caption, name);
        field.setMaxWidth(112);
        grid.addRow(row, caption, field);
    }

    private static void configure(TextField field, Label caption, String description) {
        field.getStyleClass().add("scenario-number");
        field.setPrefColumnCount(5);
        field.setMaxWidth(Double.MAX_VALUE);
        field.setAccessibleText(description);
        if (caption != null) caption.setLabelFor(field);
    }

    private static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        return label;
    }

    private static VBox section(String name, String hint, Node controls) {
        var contents = new VBox(10);
        contents.getStyleClass().add("ops-detail");
        if (hint != null) contents.getChildren().add(label(hint, "muted"));
        contents.getChildren().add(controls);
        return OperationsView.section(name, contents);
    }

    private static void layoutColumns(GridPane grid, VBox parkingSettings, boolean wide) {
        var first = new ColumnConstraints();
        first.setPercentWidth(wide ? 50 : 100);
        grid.getColumnConstraints().setAll(first);
        if (wide) {
            var second = new ColumnConstraints();
            second.setPercentWidth(50);
            grid.getColumnConstraints().add(second);
        }
        GridPane.setConstraints(parkingSettings, wide ? 1 : 0, wide ? 0 : 1);
    }
}
