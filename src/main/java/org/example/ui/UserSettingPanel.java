
package org.example.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.example.model.AirportConfiguration;

import java.util.LinkedHashMap;
import java.util.Map;
import org.example.config.SimulationConfig;

public final class UserSettingPanel extends ScrollPane {

    private final VBox content = new VBox(18);

    private final Map<String, TextField> fields =
            new LinkedHashMap<>();

    private final Map<String, String> defaults =
            new LinkedHashMap<>();

    private final CheckBox anomalyEnabled =
            new CheckBox("Enable user anomalies");

    private final Label message = new Label();

    public UserSettingPanel(AirportConfiguration airport) {

        setFitToWidth(true);
        content.setPadding(new Insets(24));

        Label title = new Label("User Simulation Settings");

        title.setStyle(
                "-fx-font-size: 24px; -fx-font-weight: bold;");

        Label subtitle = new Label(
                "Configure user arrivals, parking duration "
                        + "and abnormal behaviour.");

        subtitle.getStyleClass().add("muted");

        content.getChildren().addAll(title, subtitle);

        // 1. User generation
        GridPane generation = createGrid();

        addField(generation, 0,
                "Minimum arrival interval (seconds)",
                "arrival.minSeconds", "6");

        addField(generation, 1,
                "Maximum arrival interval (seconds)",
                "arrival.maxSeconds", "24");

        addField(generation, 2,
                "Maximum concurrent users",
                "users.maxConcurrent", "1000");

        addSection("User Generation", generation);

        // 2. Zone distribution
        GridPane zones = createGrid();

        int row = 0;

        for (String zoneId : airport.zones().keySet()) {

            addField(zones, row++,
                    "Zone " + zoneId + " weight",
                    "zone." + airport.airportId()
                            + "." + zoneId,
                    "10");
        }

        addSection("Zone Distribution", zones);

        // 3. Parking duration
        GridPane duration = createGrid();

        addDurationBand(duration, 0,
                "short", "85", "30", "1439");

        addDurationBand(duration, 3,
                "medium", "10", "1440", "4320");

        addDurationBand(duration, 6,
                "long", "4", "4321", "10080");

        addDurationBand(duration, 9,
                "extended", "1", "10081", "43200");

        addField(duration, 12,
                "Transport minimum (minutes)",
                "duration.transport.minMinutes", "30");

        addField(duration, 13,
                "Transport maximum (minutes)",
                "duration.transport.maxMinutes", "720");

        addSection("Parking Duration", duration);

        // 4. Anomaly settings
        GridPane anomalies = createGrid();

        anomalyEnabled.setSelected(true);

        addField(anomalies, 0,
                "Wrong parking probability (%)",
                "anomaly.wrongParkingPercent", "2");

        addField(anomalies, 1,
                "Entry delay probability (%)",
                "anomaly.entryDelayPercent", "1");

        addField(anomalies, 2,
                "Exit delay probability (%)",
                "anomaly.exitDelayPercent", "1");

        addField(anomalies, 3,
                "Overstay probability (%)",
                "anomaly.overstayPercent", "2");

        VBox anomalyBox = new VBox(
                12, anomalyEnabled, anomalies);

        anomalies.disableProperty().bind(
                anomalyEnabled.selectedProperty().not());

        addSection("Anomaly Settings", anomalyBox);

        // 5. Entry and exit travel time
        GridPane travel = createGrid();

        addField(travel, 0,
                "Normal entry minimum (seconds)",
                "entry.normal.minSeconds", "45");

        addField(travel, 1,
                "Normal entry maximum (seconds)",
                "entry.normal.maxSeconds", "150");

        addField(travel, 2,
                "Delayed entry minimum (seconds)",
                "entry.delay.minSeconds", "600");

        addField(travel, 3,
                "Delayed entry maximum (seconds)",
                "entry.delay.maxSeconds", "1800");

        addField(travel, 4,
                "Normal exit minimum (seconds)",
                "exit.normal.minSeconds", "60");

        addField(travel, 5,
                "Normal exit maximum (seconds)",
                "exit.normal.maxSeconds", "180");

        addField(travel, 6,
                "Delayed exit minimum (seconds)",
                "exit.delay.minSeconds", "600");

        addField(travel, 7,
                "Delayed exit maximum (seconds)",
                "exit.delay.maxSeconds", "1800");

        addSection("Entry and Exit Travel Time", travel);

        // 6. Overstay duration
        GridPane overstay = createGrid();

        addField(overstay, 0,
                "Minimum extra duration (minutes)",
                "overstay.minMinutes", "30");

        addField(overstay, 1,
                "Maximum extra duration (minutes)",
                "overstay.maxMinutes", "180");

        addSection("Overstay Duration", overstay);

        // Buttons
        Button reset = new Button("Reset Defaults");

        Button apply = new Button("Apply Settings");

        apply.getStyleClass().add("primary-button");

        reset.setOnAction(event -> resetDefaults());

        apply.setOnAction(event -> applySettings());

        HBox buttons = new HBox(12, reset, apply);

        buttons.setAlignment(Pos.CENTER_RIGHT);

        content.getChildren().addAll(buttons, message);

        setContent(content);
    }

    private GridPane createGrid() {

        GridPane grid = new GridPane();

        grid.setHgap(24);
        grid.setVgap(10);

        ColumnConstraints labels =
                new ColumnConstraints();

        labels.setPercentWidth(65);

        ColumnConstraints inputs =
                new ColumnConstraints();

        inputs.setPercentWidth(35);

        grid.getColumnConstraints().addAll(
                labels, inputs);

        return grid;
    }

    private void addField(
            GridPane grid,
            int row,
            String label,
            String key,
            String defaultValue) {

        TextField field = new TextField(defaultValue);

        field.setMaxWidth(Double.MAX_VALUE);

        fields.put(key, field);
        defaults.put(key, defaultValue);

        grid.add(new Label(label), 0, row);
        grid.add(field, 1, row);
    }

    private void addDurationBand(
            GridPane grid,
            int row,
            String name,
            String weight,
            String min,
            String max) {

        addField(grid, row,
                name + " duration weight",
                "duration." + name + ".weight", weight);

        addField(grid, row + 1,
                name + " minimum (minutes)",
                "duration." + name + ".minMinutes", min);

        addField(grid, row + 2,
                name + " maximum (minutes)",
                "duration." + name + ".maxMinutes", max);
    }

    private void addSection(
            String name,
            javafx.scene.Node node) {

        Label heading = new Label(name);

        heading.setStyle(
                "-fx-font-size: 17px; -fx-font-weight: bold;");

        VBox section = new VBox(12, heading, node);

        section.setPadding(new Insets(18));

        section.setStyle("""
                -fx-background-color: white;
                -fx-background-radius: 10;
                -fx-border-color: #dce3eb;
                -fx-border-radius: 10;
                """);

        content.getChildren().add(section);
    }

    private void resetDefaults() {

        defaults.forEach((key, value) ->
                fields.get(key).setText(value));

        anomalyEnabled.setSelected(true);

        message.setText("Default settings restored.");
    }


    private void applySettings() {

        Map<String, String> values = new LinkedHashMap<>();

        try {

            // 1. Read all values from UI
            for (var entry : fields.entrySet()) {

                String value =
                        entry.getValue().getText().trim();

                if (value.isEmpty()) {
                    throw new IllegalArgumentException(
                            "Please fill in: " + entry.getKey());
                }

                double number = Double.parseDouble(value);

                if (!Double.isFinite(number) || number < 0) {
                    throw new IllegalArgumentException(
                            "Invalid value: " + entry.getKey());
                }

                if (entry.getKey().endsWith("Percent")
                        && (number > 100
                        || number != Math.floor(number))) {

                    throw new IllegalArgumentException(
                            "Probability must be an integer between 0 and 100");
                }

                values.put(entry.getKey(), value);
            }

            // 2. Read anomaly switch
            values.put(
                    "anomaly.enabled",
                    Boolean.toString(anomalyEnabled.isSelected()));

            // 3. Apply settings to SimulationConfig
            SimulationConfig.applySettings(values);

            // 4. Show success message
            message.setStyle("-fx-text-fill: #15803d;");

            message.setText(
                    "Settings successfully applied to the simulation!");

        } catch (NumberFormatException exception) {

            message.setStyle("-fx-text-fill: #dc2626;");

            message.setText(
                    "Please enter valid numeric values.");

        } catch (IllegalArgumentException exception) {

            message.setStyle("-fx-text-fill: #dc2626;");

            message.setText(exception.getMessage());
        }
    }

}
