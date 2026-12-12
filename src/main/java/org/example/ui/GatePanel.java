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
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.example.model.AirportConfiguration;
import org.example.simulation.GateForecast;
import org.example.simulation.GateForecast.Journey;
import org.example.simulation.GateForecast.Status;

final class GatePanel extends VBox {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter FLIGHT_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private final ChoiceBox<Integer> window = new ChoiceBox<>();
    private final TableView<Journey> journeys = new TableView<>();
    private final Label empty = new Label();
    private final Label subject = label("", "gate-subject");
    private final Label user = label("", "gate-vehicle-dimensions");
    private final Label vehicleType = new Label();
    private final Label dimensions = label("", "gate-vehicle-dimensions");
    private final Label status = new Label();
    private final Label reassignment = label("", "gate-bay-before");
    private final Leg drive = new Leg("Drive", "drive");
    private final Leg park = new Leg("Park & get out", "park");
    private final Label flightLabel = label("", "gate-flight-link");
    private final Tooltip flightTooltip = new Tooltip();
    private final Leg walk = new Leg("Walk to terminal", "walk", flightLabel);
    private final String airportId;
    private final GateRouteMap map;
    private final VBox details;
    private final Label prompt = label("Select a vehicle to see its route", "gate-empty");
    private boolean refreshing;

    GatePanel(AirportConfiguration airport, Runnable refresh) {
        super(14);
        getStyleClass().add("gate-page");
        setId("gate-panel");
        airportId = airport.airportId();
        map = new GateRouteMap(airport);
        flightLabel.setId("gate-flight");
        flightLabel.setMinHeight(USE_PREF_SIZE);
        flightTooltip.setShowDelay(Duration.millis(250));
        flightTooltip.setShowDuration(Duration.seconds(15));
        flightLabel.setTooltip(flightTooltip);

        window.getItems().setAll(5, 15, 30);
        window.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(Integer value) { return value == null ? "" : "Next " + value + " min"; }
            @Override public Integer fromString(String value) { throw new UnsupportedOperationException(); }
        });
        window.setValue(15);
        window.valueProperty().addListener((obs, old, value) -> refresh.run());
        var forecastWindow = new HBox(8, label("Entry forecast", "gate-vehicle-dimensions"), window);
        forecastWindow.setAlignment(Pos.CENTER_LEFT);
        var heading = new HBox(18, label("Gate journeys", "gate-page-title"), forecastWindow);
        heading.setAlignment(Pos.CENTER_LEFT);
        getChildren().add(heading);

        journeys.setId("gate-journeys");
        journeys.setPlaceholder(empty);
        journeys.getStyleClass().add("gate-table");
        journeys.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        journeys.setFixedCellSize(36);
        addColumn("Plate", 130, Journey::plate);
        addColumn("Next UTC", 90, j -> time(j.nextAt()));
        addColumn("Bay", 94, j -> j.bay() == null ? "—" : j.bay());
        addColumn("Terminal", 76, Journey::terminal);
        addColumn("Stage", 140, j -> j.status().label());
        journeys.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> {
            if (!refreshing) showJourney(selected);
        });

        subject.setId("gate-subject");
        user.setId("gate-user");
        vehicleType.setId("gate-vehicle-type");
        dimensions.setId("gate-vehicle-dimensions");
        reassignment.setId("gate-reassignment");
        reassignment.managedProperty().bind(reassignment.visibleProperty());
        var identity = new FlowPane(10, 4, subject, vehicleType, status);
        identity.setAlignment(Pos.CENTER_LEFT);
        var legs = new GridPane();
        legs.setHgap(8);
        legs.getColumnConstraints().addAll(column(), column(), column());
        legs.addRow(0, drive, park, walk);

        var legend = new HBox(16, label("━  Drive", "gate-legend-drive"),
                label("●  Parking bay", "gate-legend-park"), label("┄  Walk", "gate-legend-walk"));
        legend.setAlignment(Pos.CENTER);
        details = new VBox(8, identity, user, dimensions, reassignment, legs, legend, map);
        details.getStyleClass().add("gate-details");
        VBox.setVgrow(map, Priority.ALWAYS);
        details.managedProperty().bind(details.visibleProperty());
        prompt.managedProperty().bind(prompt.visibleProperty());
        var detailScroll = new ScrollPane(new VBox(prompt, details));
        detailScroll.getStyleClass().add("gate-journey-scroll");
        detailScroll.setFitToWidth(true);
        detailScroll.setFitToHeight(true);
        detailScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        var routeCard = section("Selected journey", detailScroll);
        VBox.setVgrow(details, Priority.ALWAYS);

        var list = section("Vehicles and their routes", journeys);
        list.setPrefWidth(510);
        list.setMinWidth(350);
        routeCard.setPrefWidth(640);
        routeCard.setMinWidth(435);
        HBox.setHgrow(list, Priority.SOMETIMES);
        HBox.setHgrow(routeCard, Priority.ALWAYS);
        var columns = new HBox(14, list, routeCard);
        VBox.setVgrow(columns, Priority.ALWAYS);
        getChildren().add(columns);
        update(GateForecast.Snapshot.EMPTY);
    }

    int windowMinutes() {
        return window.getValue();
    }

    void update(GateForecast.Snapshot view) {
        empty.setText(view.clock() == null ? "Use Play or Step to start the simulation" : "No journeys in this time window");
        var selected = journeys.getSelectionModel().getSelectedItem();
        refreshing = true;
        if (!journeys.getItems().equals(view.journeys())) journeys.getItems().setAll(view.journeys());
        var current = selected == null ? null : view.journeys().stream()
                .filter(journey -> journey.number() == selected.number()).findFirst().orElse(null);
        if (current == null && !view.journeys().isEmpty()) current = view.journeys().getFirst();
        if (current != null) journeys.getSelectionModel().select(current);
        else journeys.getSelectionModel().clearSelection();
        refreshing = false;
        showJourney(current);
    }

    private void showJourney(Journey journey) {
        details.setVisible(journey != null);
        prompt.setVisible(journey == null);
        if (journey == null) {
            map.select(null, null, null, null, false);
            return;
        }
        subject.setText(journey.plate());
        user.setText("Parking user · " + journey.userId());
        vehicleType.setText(switch (journey.vehicleType()) {
            case CAR -> "Car";
            case MOTORCYCLE -> "Motorcycle";
            case COMMERCIAL -> "Commercial / Utility";
        });
        vehicleType.getStyleClass().setAll("label", "gate-pill", switch (journey.vehicleType()) {
            case CAR -> "gate-vehicle-car";
            case MOTORCYCLE -> "gate-vehicle-motorcycle";
            case COMMERCIAL -> "gate-vehicle-commercial";
        });
        var size = journey.size();
        dimensions.setText("Length %d cm · Width %d cm · Height %d cm"
                .formatted(size.lengthCm(), size.widthCm(), size.maxHeightCm()));

        status.setText(journey.status().label());
        status.getStyleClass().setAll("label", "gate-pill", switch (journey.status()) {
            case DRIVING, WALKING, BOOKED -> "gate-status-confirmed";
            case PREVIEW, REROUTED -> "gate-status-preview";
            case RECHECK -> "gate-status-neutral";
        });
        var old = journey.previous();
        reassignment.setVisible(old != null);
        if (old != null) {
            reassignment.setText("Lane closed · " + old.id() + " → "
                    + (journey.bay() == null ? "No alternative yet" : journey.bay()));
        }

        boolean active = journey.status() == Status.DRIVING || journey.status() == Status.WALKING;
        drive.show("Entry " + journey.gate(), (active ? "Entered " : "Planned ") + time(journey.at()) + " UTC");
        park.show(journey.bay() == null ? "Bay pending" : journey.bay(),
                journey.atBay() == null ? "Awaiting confirmation"
                        : (journey.status() == Status.WALKING ? "Parked " : "ETA ") + time(journey.atBay()) + " UTC");

        var flight = journey.flight();
        String information;
        if (flight.number() == null) {
            flightLabel.setText(flight.airline() == null ? "Terminal " + journey.terminal() : "Airline " + flight.airline());
            information = "Destination " + journey.terminal();
        } else {
            flightLabel.setText((flight.departure() ? "Departure " : "Arrivals pickup ") + flight.number());
            String route = flight.departure() ? airportId + " → " + flight.remoteAirport()
                    : flight.remoteAirport() + " → " + airportId;
            information = flight.number() + "\nTerminal " + journey.terminal() + "\nAirline " + flight.airline()
                    + "\n" + route + "\n" + (flight.departure() ? "Scheduled departure " : "Scheduled arrival ")
                    + FLIGHT_TIME.format(Instant.ofEpochSecond(flight.scheduledAt()));
        }
        flightTooltip.setText(information);
        flightLabel.setAccessibleText(information);
        var estimate = journey.walk();
        if (estimate == null) {
            walk.show(journey.terminal(), "Route pending");
        } else {
            walk.show(journey.terminal(), (estimate.people() == 1 ? "1 person" : estimate.people() + " people")
                    + " · " + estimate.distance() + " m\nETA " + time(estimate.at()) + " UTC");
        }
        map.select(journey.atBay() == null ? null : journey.gate(), journey.zone(),
                journey.bay(), journey.terminal(), estimate != null);
    }

    private void addColumn(String title, int width, Function<Journey, String> text) {
        var column = new TableColumn<Journey, String>(title);
        column.setPrefWidth(width);
        column.setReorderable(false);
        column.setSortable(false);
        column.setCellValueFactory(row -> new ReadOnlyStringWrapper(text.apply(row.getValue())));
        journeys.getColumns().add(column);
    }

    private static ColumnConstraints column() {
        var value = new ColumnConstraints();
        value.setPercentWidth(100.0 / 3);
        return value;
    }

    private static VBox section(String title, Node content) {
        var heading = label(title, "gate-section-title");
        heading.setMaxWidth(Double.MAX_VALUE);
        var card = new VBox(heading, content);
        card.getStyleClass().add("gate-section");
        VBox.setVgrow(content, Priority.ALWAYS);
        return card;
    }

    private static Label label(String text, String cssClass) {
        var label = new Label(text);
        label.getStyleClass().add(cssClass);
        label.setWrapText(true);
        return label;
    }

    private static String time(long seconds) {
        return TIME.format(Instant.ofEpochSecond(seconds));
    }

    private static final class Leg extends VBox {
        private final Label place = label("", "gate-leg-place");
        private final Label note = label("", "gate-leg-note");

        private Leg(String title, String style, Node... details) {
            super(4);
            setId("gate-leg-" + style);
            getStyleClass().addAll("gate-leg", "gate-leg-" + style);
            note.setMinHeight(USE_PREF_SIZE);
            setMinHeight(USE_PREF_SIZE);
            getChildren().addAll(label(title, "gate-leg-title"), place);
            getChildren().addAll(details);
            getChildren().add(note);
            setMaxWidth(Double.MAX_VALUE);
            setMaxHeight(Double.MAX_VALUE);
        }

        private void show(String location, String description) {
            place.setText(location);
            note.setText(description);
        }
    }
}
