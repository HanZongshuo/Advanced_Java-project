package org.example.ui;

import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Polygon;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingLane;
import org.example.model.ParkingSpot;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.Vehicle.VehicleType;
import org.example.persistence.MysqlAirportRepository;
import org.example.persistence.SimulationView;
import org.example.simulation.SimulationRunner;
import org.example.billing.BillingView;

public final class AirportDashboard {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("MMM dd  ·  HH:mm:ss 'UTC'", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter EVENT_TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);

    private final AirportConfiguration airport;
    private final MysqlAirportRepository repository;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task ->
            Thread.ofPlatform().daemon().name("parking-dashboard-db").unstarted(task));
    private final BorderPane root = new BorderPane();
    private final BorderPane page = new BorderPane();
    private final Label time = new Label();
    private final Label modeLabel = new Label();
    private final Label issue = new Label();
    private final Button play = new Button("Play");
    private final Button step = new Button("Step");
    private final Button back = new Button("Back 1 min");
    private final Slider scrubber = new Slider();
    private final ChoiceBox<Speed> speeds = new ChoiceBox<>();
    private final ToggleButton overviewTab = new ToggleButton("Overview");
    private final ToggleButton zoneTab = new ToggleButton("Zone detail");
    private final ToggleButton replayTab = new ToggleButton("Replay");
    private final ToggleButton billingTab = new ToggleButton("Bills");
    private final BillingPanel billingPanel = new BillingPanel(() -> request(Request.REFRESH));
    private final Label overall = new Label();
    private final Label overviewCounts = new Label();
    private final Label departingNow = new Label();
    private final Label exitedTotal = new Label();
    private final VBox exitFeed = new VBox(6);
    private final VBox zoneExitFeed = new VBox(6);
    private final Label zoneTitle = sectionTitle("");
    private final Label zoneSummary = new Label();
    private final VBox categories = new VBox(8);
    private final VBox alerts = new VBox(6);
    private final ChoiceBox<String> zonePicker = new ChoiceBox<>();
    private final ChoiceBox<LaneGroup> lanePicker = new ChoiceBox<>();
    private final TextField search = new TextField();
    private final ListView<VehicleRow> vehicleList = new ListView<>();
    private final ListView<String> history = new ListView<>();
    private final VBox spotDetails = new VBox(8);

    private final LaneCanvas laneCanvas = new LaneCanvas(this::selectSpot);
    private final LaneCanvas replayLanes = new LaneCanvas(spot -> {
        replaySpot = spot;
        renderReplay();
    });
    private final VBox replayVisual = new VBox();
    private final Button replayZoomButton = new Button("Zone lanes");
    private final Label replaySelection = new Label();
    private ScrollPane replayLaneScroll;
    private final AirportMapPanel airportMap;
    private final AirportMapPanel replayMap;
    private final Node overview;
    private final Node zone;
    private final Node replay;

    private Screen screen = Screen.OVERVIEW;
    private final Timeline polling = new Timeline(new KeyFrame(Duration.seconds(1), event -> tick()));
    private final Timeline pulse = new Timeline(new KeyFrame(Duration.millis(470), event -> pulseLaneStates()));


    private SimulationView view;
    private String selectedZone;
    private String selectedSpot;
    private String replaySpot;
    private Long replayAt;
    private boolean replayZoom;
    private boolean configuringControls;
    private boolean selectingVehicle;
    private boolean playing;
    private boolean busy;
    private boolean closed;
    private Request queued;
    private double virtualFraction;

    // Used only by the database worker.
    private SimulationRunner.Playback playback;

    AirportDashboard(AirportConfiguration airport, MysqlAirportRepository repository) {
        this.airport = airport;
        this.repository = repository;
        selectedZone = airport.zones().keySet().iterator().next();
        var initial = new LinkedHashMap<String, SpotStatus>();
        airport.spots().forEach((id, spot) -> initial.put(id, spot.status()));
        view = new SimulationView(null, null, null, false, initial, Map.of(), List.of(), SimulationView.ExitFlow.EMPTY);
        airportMap = new AirportMapPanel(airport, this::openZone);
        replayMap = new AirportMapPanel(airport, zoneId -> {
            selectedZone = zoneId;
            replaySpot = null;
            replayZoom = true;
            render();
        });
        overview = buildOverview();
        zone = buildZone();
        replay = buildReplay();

        root.setTop(buildHeader());
        root.setBottom(buildFooter());
        root.setCenter(page);
        showScreen(Screen.OVERVIEW);
        polling.setCycleCount(Timeline.INDEFINITE);
        pulse.setCycleCount(Timeline.INDEFINITE);
    }

    public static void open(AirportConfiguration airport, MysqlAirportRepository repository) {
        Platform.startup(() -> new AirportDashboard(airport, repository).show(new Stage()));
    }

    void show(Stage stage) {
        var scene = new Scene(root, 1440, 900);
        scene.getStylesheets().add(Objects.requireNonNull(
                AirportDashboard.class.getResource("/parking-dashboard.css")).toExternalForm());
        stage.setTitle(airport.airportId() + " Parking");
        stage.setMinWidth(1000);
        stage.setMinHeight(680);
        stage.setScene(scene);
        stage.setOnHidden(event -> close());
        stage.show();
        request(Request.REFRESH);
        polling.play();
        pulse.play();
    }

    private Node buildHeader() {
        var name = new Label(airport.airportId() + " Parking");
        name.getStyleClass().add("brand");
        var subtitle = new Label(airport.name());
        subtitle.getStyleClass().add("muted");
        var aircraft = new Polygon(0, 12, 11, 13, 23, 0, 30, 0, 24, 13,
                35, 11, 39, 15, 24, 21, 21, 34, 16, 34, 16, 23, 8, 25, 5, 22, 10, 18, 0, 16);
        aircraft.getStyleClass().add("brand-mark");
        var identity = new HBox(13, aircraft, name, subtitle);
        identity.setAlignment(Pos.CENTER_LEFT);

        overall.getStyleClass().add("metric");
        overviewCounts.getStyleClass().add("muted");
        var kpi = new HBox(17, new VBox(5, sectionTitle("Overall occupancy"), overviewCounts), overall);
        kpi.setAlignment(Pos.CENTER_LEFT);
        kpi.getStyleClass().add("header-kpi");
        var identityRow = new HBox(18, identity, stretch(), kpi);
        identityRow.setAlignment(Pos.CENTER_LEFT);
        var navigation = new HBox(9);
        var bar = new VBox(10, identityRow, navigation);
        bar.getStyleClass().add("header");

        overviewTab.setId("overview-tab");
        zoneTab.setId("zone-tab");
        replayTab.setId("replay-tab");
        billingTab.setId("billing-tab");
        var toggles = new ToggleGroup();
        for (ToggleButton tab : List.of(overviewTab, zoneTab, replayTab, billingTab)) {
            tab.setToggleGroup(toggles);
            tab.getStyleClass().add("nav-tab");
        }
        overviewTab.setOnAction(event -> showScreen(Screen.OVERVIEW));
        zoneTab.setOnAction(event -> openZone(selectedZone));
        replayTab.setOnAction(event -> showScreen(Screen.REPLAY));
        billingTab.setOnAction(event -> showScreen(Screen.BILLS));
        navigation.getChildren().addAll(overviewTab, zoneTab, replayTab, billingTab);
        return bar;
    }

    private Node buildFooter() {
        time.setId("virtual-clock");
        time.getStyleClass().add("clock");
        modeLabel.getStyleClass().add("mode-tag");
        issue.getStyleClass().add("error");
        play.setId("play");
        play.getStyleClass().add("primary-button");
        step.setId("step");
        back.setId("back");
        scrubber.setId("replay-timeline");
        speeds.setId("playback-speed");
        speeds.getItems().setAll(new Speed(.5), new Speed(1), new Speed(2), new Speed(5), new Speed(20), new Speed(60), new Speed(120), new Speed(300));
        speeds.getSelectionModel().select(1);
        play.setOnAction(event -> {
            issue.setText("");
            playing = !playing;
            virtualFraction = 0;
            updateControls();
            if (!playing) {
                request(Request.REFRESH);
            }
        });
        step.setOnAction(event -> {
            issue.setText("");
            playing = false;
            if (screen == Screen.REPLAY) {
                seekBy(1);
            } else {
                request(Request.STEP);
            }
            updateControls();
        });
        back.setOnAction(event -> {
            showScreen(Screen.REPLAY);
            seekBy(-60);
        });

        var bar = new HBox(10, modeLabel, time, stretch(), back, step, play, new Label("Speed"), speeds);
        bar.getStyleClass().add("transport");
        bar.setAlignment(Pos.CENTER_LEFT);
        var footer = new VBox(4, issue, bar);
        issue.managedProperty().bind(issue.textProperty().isNotEmpty());
        issue.visibleProperty().bind(issue.managedProperty());
        return footer;
    }

    private Node buildOverview() {
        departingNow.setId("departing-count");
        departedStyle(departingNow);
        exitedTotal.setId("exited-count");
        departedStyle(exitedTotal);
        var movement = new HBox(18, movementMetric("To exit", departingNow),
                movementMetric("Exited this run", exitedTotal), stretch());
        movement.getStyleClass().add("movement-stats");
        exitFeed.setId("exit-feed");
        var summary = card(sectionTitle("Airport map"), airportMap, legend(), movement,
                sectionTitle("Exit activity"), exitFeed);
        var sidebar = new VBox(14, sectionCard("Occupancy by category", categories),
                sectionCard("Notifications", alerts));
        sidebar.setPrefWidth(330);
        sidebar.setMinWidth(280);
        return columns(scroll(summary), scroll(sidebar));
    }

    private Node buildZone() {
        zonePicker.getItems().setAll(airport.zones().keySet());
        zonePicker.valueProperty().addListener((obs, previous, selected) -> {
            if (!configuringControls && selected != null) {
                openZone(selected);
            }
        });
        lanePicker.valueProperty().addListener((obs, previous, selected) -> {
            if (!configuringControls) {
                renderZone();
            }
        });
        zonePicker.setId("zone-picker");
        lanePicker.setId("lane-picker");
        search.setId("spot-search");
        spotDetails.setId("spot-details");
        search.setPromptText("Search by spot ID");
        search.setPrefColumnCount(11);
        search.textProperty().addListener((obs, previous, selected) -> renderZone());
        search.setOnAction(event -> filteredSpotIds().stream().findFirst().ifPresent(this::selectSpot));
        var filters = new HBox(10, new Label("Zone"), zonePicker, new Label("Lane group"), lanePicker, stretch(), search);
        filters.setAlignment(Pos.CENTER_LEFT);

        var laneScroll = scroll(laneCanvas);
        laneScroll.viewportBoundsProperty().addListener((obs, previous, bounds) -> laneCanvas.viewportWidth(bounds.getWidth()));
        VBox.setVgrow(laneScroll, Priority.ALWAYS);
        var main = card(zoneTitle, zoneSummary, filters, laneScroll, legend());

        vehicleList.setPrefHeight(270);
        vehicleList.setPlaceholder(new Label("No assigned vehicles in this view"));
        vehicleList.getSelectionModel().selectedItemProperty().addListener((obs, previous, selected) -> {
            if (!selectingVehicle && selected != null) {
                selectSpot(selected.spotId());
            }
        });
        zoneExitFeed.setId("zone-exit-feed");
        var detail = new VBox(14, sectionCard("Assigned vehicles", vehicleList),
                card(spotDetails), sectionCard("Departing from zone", zoneExitFeed));
        detail.setPrefWidth(340);
        detail.setMinWidth(295);
        return columns(main, scroll(detail));
    }

    private Node buildReplay() {
        history.setPlaceholder(new Label("No recorded events for this zone at this time"));
        history.setPrefHeight(330);
        var returnButton = new Button("Return to live");
        returnButton.setOnAction(event -> showScreen(Screen.OVERVIEW));
        replayZoomButton.setId("replay-zone-lanes");
        replayZoomButton.setOnAction(event -> {
            replayZoom = !replayZoom;
            renderReplay();
        });
        replayLaneScroll = scroll(replayLanes);
        replayLaneScroll.setPrefViewportHeight(395);
        replayLaneScroll.viewportBoundsProperty().addListener((obs, old, bounds) ->
                replayLanes.viewportWidth(bounds.getWidth()));
        var header = new HBox(10, sectionTitle("Historical replay"), stretch(), replayZoomButton, returnButton);
        header.setAlignment(Pos.CENTER_LEFT);
        scrubber.setBlockIncrement(60);
        scrubber.valueProperty().addListener((obs, previous, value) -> {
            if (!configuringControls && screen == Screen.REPLAY && view.liveAt() != null) {
                replayAt = Math.round(value.doubleValue());
                request(Request.REFRESH);
            }
        });
        var map = card(header, replayVisual, new Label("Virtual timeline   ·   read-only"), scrubber, legend());
        var list = card(sectionTitle("Event log"), history, replaySelection);
        replaySelection.setWrapText(true);
        list.setPrefWidth(395);
        list.setMinWidth(315);
        return columns(scroll(map), list);
    }

    private void showScreen(Screen next) {
        boolean modeChange = (screen == Screen.REPLAY) != (next == Screen.REPLAY);
        if (modeChange) {
            playing = false;
            virtualFraction = 0;
            replayAt = next == Screen.REPLAY ? view.liveAt() : null;
        }
        screen = next;
        switch (next) {
            case OVERVIEW -> { overviewTab.setSelected(true); page.setCenter(overview); }
            case ZONE -> { zoneTab.setSelected(true); page.setCenter(zone); }
            case REPLAY -> { replayTab.setSelected(true); page.setCenter(replay); }
            case BILLS -> { billingTab.setSelected(true); page.setCenter(billingPanel); }
        }
        if (modeChange || next == Screen.BILLS) {
            request(Request.REFRESH);
        }
        render();
    }

    private void openZone(String zoneId) {
        if (!Objects.equals(zoneId, selectedZone) || !Objects.equals(zoneId, zonePicker.getValue())
                || lanePicker.getItems().isEmpty()) {
            selectedZone = zoneId;
            selectedSpot = null;
            search.clear();
            configureLanes();
        }
        showScreen(Screen.ZONE);
    }

    private void configureLanes() {
        List<ParkingLane> lanes = airport.lanes().values().stream()
                .filter(lane -> lane.zoneId().equals(selectedZone)).toList();
        var groups = new ArrayList<LaneGroup>();
        groups.add(new LaneGroup("All lanes", lanes));
        for (int start = 0; start < lanes.size(); start += 5) {
            List<ParkingLane> batch = lanes.subList(start, Math.min(start + 5, lanes.size()));
            if (batch.size() > 1 && batch.size() < lanes.size()) {
                groups.add(new LaneGroup(batch.getFirst().laneId() + " – " + batch.getLast().laneId(), batch));
            }
        }
        lanes.forEach(lane -> groups.add(new LaneGroup(lane.laneId(), List.of(lane))));
        configuringControls = true;
        zonePicker.setValue(selectedZone);
        lanePicker.getItems().setAll(groups);
        lanePicker.getSelectionModel().selectFirst();
        configuringControls = false;
    }

    private void pulseLaneStates() {
        if (screen == Screen.ZONE) {
            laneCanvas.pulse();
        } else if (screen == Screen.REPLAY && replayZoom) {
            replayLanes.pulse();
        }
    }

    private void tick() {
        if (screen == Screen.REPLAY) {
            if (playing) {
                long seconds = elapsedVirtualSeconds();
                if (seconds > 0) {
                    seekBy(seconds);
                }
            }
            return;
        }
        if (busy) {
            return;
        }
        long elapsed = playing ? elapsedVirtualSeconds() : 0;
        request(elapsed == 0 ? Request.REFRESH : new Request(elapsed, false));
    }

    private long elapsedVirtualSeconds() {
        virtualFraction += speeds.getValue().multiplier();
        long seconds = (long) virtualFraction;
        virtualFraction -= seconds;
        return seconds;
    }

    private void seekBy(long seconds) {
        if (view.liveAt() != null) {
            long base = replayAt == null ? view.liveAt() : replayAt;
            replayAt = Math.clamp(base + seconds, view.startAt(), view.liveAt());
            if (seconds > 0 && replayAt.equals(view.liveAt())) {
                playing = false;
            }
            request(Request.REFRESH);
        }
    }

    private void request(Request operation) {
        if (closed) {
            return;
        }
        if (busy) {
            queued = operation.step() ? operation : queued == null ? Request.REFRESH : queued;
            return;
        }
        boolean live = screen != Screen.REPLAY;
        Long target = live ? null : replayAt == null ? view.liveAt() : replayAt;
        boolean keepPlayback = live && playing;
        BillingView.Filter billingFilter = screen == Screen.BILLS ? billingPanel.filter() : null;
        busy = true;
        worker.execute(() -> {
            SimulationView nextView = null;
            BillingView nextBilling = null;
            String failure = null;
            try {
                if (live && (operation.seconds() > 0 || operation.step())) {
                    if (playback == null) {
                        playback = repository.openPlayback(airport);
                    }
                    if (operation.step()) {
                        playback.step();
                    } else {
                        playback.advance(operation.seconds());
                    }
                }
                if (!keepPlayback) {
                    closePlayback();
                }
                nextView = repository.readSimulationView(airport.airportId(), target);
                if (billingFilter != null) {
                    nextBilling = repository.readBillingView(airport.airportId(), nextView.liveAt(), billingFilter);
                }
            } catch (Exception error) {
                failure = error.getMessage() == null ? error.toString() : error.getMessage();
                closePlayback();
            }
            SimulationView completed = nextView;
            String message = failure;
            BillingView billingResult = nextBilling;
            Platform.runLater(() -> {
                completed(live, target, completed, message);
                if (!closed && message == null && screen == Screen.BILLS && billingResult != null) {
                    billingPanel.update(billingResult);
                }
            });
        });
    }

    private void completed(boolean live, Long target, SimulationView next, String message) {
        busy = false;
        if (closed) {
            return;
        }
        if (message != null) {
            playing = false;
            issue.setText(message);
        } else if (live == (screen != Screen.REPLAY) && (live || Objects.equals(target, replayAt) || replayAt == null)) {
            view = next;
            if (live && view.liveAt() != null && !view.pendingEvents() && playing) {
                playing = false;
                queued = Request.REFRESH;
            }
            if (!live && replayAt == null) {
                replayAt = view.shownAt();
            }
            render();
        }
        updateControls();
        if (queued != null) {
            Request pending = queued;
            queued = null;
            request(pending);
        }
    }

    private void render() {
        Map<String, Occupancy> zones = new LinkedHashMap<>();
        for (var region : airport.zones().values()) {
            zones.put(region.zoneId(), occupancy(region.spotIds()));
        }
        airportMap.update(zones, selectedZone, view);
        var total = occupancy(airport.spots().keySet());
        overall.setText(total.percent() + "%");
        overviewCounts.setText(String.format("%,d / %,d parked  ·  %,d arriving", total.parked(),
                total.capacity(), total.reserved()));
        if (screen == Screen.OVERVIEW) {
            renderOverview(zones);
        } else if (screen == Screen.ZONE) {
            renderZone();
        } else if (screen == Screen.REPLAY) {
            replayMap.update(zones, selectedZone, view);
            renderReplay();
        }
        updateControls();
    }

    private void renderOverview(Map<String, Occupancy> zones) {
        var flow = view.exitFlow();
        departingNow.setText(String.format("%,d", flow.enRoute().size()));
        exitedTotal.setText(String.format("%,d", flow.exited()));
        updateExitFeed(exitFeed, flow.enRoute(), flow.recent());
        var grouped = new EnumMap<Category, List<String>>(Category.class);
        for (ParkingSpot spot : airport.spots().values()) {
            grouped.computeIfAbsent(Category.of(spot), key -> new ArrayList<>()).add(spot.spotId());
        }
        categories.getChildren().clear();
        for (Category category : Category.values()) {
            var count = occupancy(grouped.getOrDefault(category, List.of()));
            var title = new HBox(10, new Label(category.label), stretch(), new Label(
                    count.capacity() == 0 ? "—" : count.percent() + "%"));
            var progress = new ProgressBar(count.ratio());
            progress.setMaxWidth(Double.MAX_VALUE);
            categories.getChildren().add(new VBox(4, title, progress));
        }
        alerts.getChildren().clear();
        for (String placeholder : List.of("Unauthorized parking", "Parking overtime", "Device failure")) {
            var line = new HBox(8, new Label(placeholder), stretch(), new Label("Pending rules"));
            line.getStyleClass().add("notification");
            alerts.getChildren().add(line);
        }
        boolean found = false;
        for (var entry : zones.entrySet()) {
            var count = entry.getValue();
            if (count.atLeast(airport.settings().occupancyWarningPercent())) {
                boolean restricted = count.atLeast(airport.settings().allocationStopPercent());
                var line = new Label("Zone " + entry.getKey() + "  ·  "
                        + (restricted ? "Restricted" : "Occupancy warning") + "  ·  " + count.pressurePercent() + "% load");
                line.getStyleClass().add(restricted ? "alert-restricted" : "alert-warning");
                alerts.getChildren().add(line);
                found = true;
            }
        }
        if (!found) {
            alerts.getChildren().add(new Label("Zone occupancy  ·  No active warnings"));
        }
    }

    private void renderZone() {
        if (lanePicker.getValue() == null) {
            return;
        }
        var layout = airport.zones().get(selectedZone);
        var count = occupancy(layout.spotIds());
        zoneTitle.setText("Zone " + selectedZone);
        var flow = view.exitFlow();
        var spotIds = new HashSet<>(layout.spotIds());
        var leavingZone = flow.enRoute().stream().filter(vehicle -> spotIds.contains(vehicle.spotId())).toList();
        var recent = flow.recent().stream().filter(vehicle -> spotIds.contains(vehicle.spotId())).toList();
        zoneSummary.setText(String.format("%,d parked / %,d spaces   ·   %,d arriving   ·   %,d to exit   ·   %s   ·   %s",
                count.parked(), count.capacity(), count.reserved(), leavingZone.size(), zoneLevel(count),
                String.join(", ", layout.terminalIds().stream().sorted().toList())));
        updateExitFeed(zoneExitFeed, leavingZone, recent);
        if (selectedSpot != null && !layout.spotIds().contains(selectedSpot)) {
            selectedSpot = null;
        }
        laneCanvas.show(lanePicker.getValue().lanes(), view.states(), search.getText(), selectedSpot);
        var rows = filteredSpotIds().stream().filter(view.assignments()::containsKey).map(id ->
                new VehicleRow(id, view.assignments().get(id))).toList();
        if (!vehicleList.getItems().equals(rows)) {
            selectingVehicle = true;
            vehicleList.getItems().setAll(rows);
            vehicleList.getSelectionModel().select(rows.stream().filter(row -> row.spotId().equals(selectedSpot))
                    .findFirst().orElse(null));
            selectingVehicle = false;
        }
        renderSpot();
    }

    private void updateExitFeed(VBox feed, List<SimulationView.Departure> leaving,
            List<SimulationView.Departure> recent) {
        feed.getChildren().clear();
        leaving.stream().limit(4).forEach(departure -> feed.getChildren().add(departureLine(departure, true)));
        recent.stream().limit(4).forEach(departure -> feed.getChildren().add(departureLine(departure, false)));
        if (feed.getChildren().isEmpty()) {
            var empty = new Label("No exit activity at this time");
            empty.getStyleClass().add("muted");
            feed.getChildren().add(empty);
        }
    }

    private static Node departureLine(SimulationView.Departure departure, boolean enRoute) {
        var status = new Label(enRoute ? "To exit" : "Exited");
        status.getStyleClass().add(enRoute ? "flow-en-route" : "flow-exited");
        var identity = new Label(departure.plate() + "  ·  " + departure.spotId());
        var timestamp = new Label((enRoute ? "ETA " : "") + EVENT_TIME.format(Instant.ofEpochSecond(departure.exitAt())));
        timestamp.getStyleClass().add("muted");
        var row = new HBox(10, status, identity, stretch(), timestamp);
        row.getStyleClass().add("exit-row");
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private List<String> filteredSpotIds() {
        if (lanePicker.getValue() == null) {
            return List.of();
        }
        String query = search.getText().strip().toUpperCase(Locale.ROOT);
        return lanePicker.getValue().lanes().stream().flatMap(lane -> lane.spotIds().stream())
                .filter(id -> id.toUpperCase(Locale.ROOT).contains(query)).toList();
    }

    private void selectSpot(String id) {
        if (airport.spots().containsKey(id)) {
            selectedSpot = id;
            renderZone();
        }
    }

    private void renderSpot() {
        spotDetails.getChildren().clear();
        if (selectedSpot == null) {
            spotDetails.getChildren().add(new Label("Select a parking space"));
            return;
        }
        ParkingSpot bay = airport.spots().get(selectedSpot);
        spotDetails.getChildren().addAll(sectionTitle(selectedSpot),
                detailLine("Status", statusText(view.states().getOrDefault(selectedSpot, bay.status()))),
                detailLine("Category", Category.of(bay).label));
        var assignment = view.assignments().get(selectedSpot);
        if (assignment == null) {
            return;
        }
        spotDetails.getChildren().addAll(
                detailLine("Vehicle", assignment.plate() + (assignment.electric() ? " · EV" : "")),
                detailLine("User", assignment.userId() + " · " + assignment.category().replace('_', ' ')),
                detailLine("Flight", assignment.flight() + " · " + assignment.terminal() + " · " + assignment.direction()),
                detailLine("Flight time", CLOCK.format(Instant.ofEpochSecond(assignment.flightAt()))),
                detailLine("Subscription", assignment.subscription() == null ? "—" : assignment.subscription()
                        + (assignment.subscriptionValid() ? " · Valid" : " · Ineligible")));
        if (assignment.parkedOrDueAt() != null) {
            spotDetails.getChildren().add(detailLine(assignment.status() == SpotStatus.PENDING ? "ETA at bay" : "Parked at",
                    CLOCK.format(Instant.ofEpochSecond(assignment.parkedOrDueAt()))));
        }
        if (assignment.charging() || assignment.accessible()) {
            var needs = new ArrayList<String>();
            if (assignment.charging()) needs.add("Charging");
            if (assignment.accessible()) needs.add("Accessible");
            spotDetails.getChildren().add(detailLine("Requirements", String.join(" · ", needs)));
        }
    }

    private void renderReplay() {
        Node visual = replayZoom ? replayLaneScroll : replayMap;
        if (!replayVisual.getChildren().contains(visual)) {
            replayVisual.getChildren().setAll(visual);
        }
        replayZoomButton.setText(replayZoom ? "Airport map" : "Zone " + selectedZone + " lanes");
        if (replayZoom) {
            var lanes = airport.lanes().values().stream().filter(lane -> lane.zoneId().equals(selectedZone)).toList();
            replayLanes.show(lanes, view.states(), "", replaySpot);
        }
        var picked = replaySpot == null ? null : view.assignments().get(replaySpot);
        replaySelection.setText(replaySpot == null ? "" : replaySpot + "   ·   "
                + statusText(view.states().getOrDefault(replaySpot, SpotStatus.UNAVAILABLE))
                + (picked == null ? "" : "   ·   " + picked.plate() + "   ·   " + picked.flight()));
        configuringControls = true;
        if (view.startAt() != null) {
            scrubber.setMax(view.liveAt());
            scrubber.setMin(view.startAt());
            scrubber.setValue(view.shownAt());
        }
        configuringControls = false;
        scrubber.setDisable(view.liveAt() == null || view.liveAt().equals(view.startAt()));
        var spotIds = airport.zones().get(selectedZone).spotIds();
        history.getItems().setAll(view.events().stream()
                .filter(event -> event.spot() != null && spotIds.contains(event.spot())).map(event ->
                        EVENT_TIME.format(Instant.ofEpochSecond(event.time())) + "   "
                                + switch (event.type()) {
                                    case "ARRIVAL" -> "Bay assigned";
                                    case "PARK" -> "Vehicle parked";
                                    case "LEAVE_SPOT" -> "Space released";
                                    case "EXIT" -> "Vehicle exited";
                                    default -> event.type();
                                } + "   ·   " + event.spot()).toList());
    }

    private void updateControls() {
        boolean replaying = screen == Screen.REPLAY;
        time.setText(view.shownAt() == null ? "Virtual clock —" : CLOCK.format(Instant.ofEpochSecond(view.shownAt())));
        modeLabel.setText(replaying ? "Replay · Read-only" : playing ? "Live" : "Paused");
        play.setText(playing ? "Pause" : "Play");
        play.setDisable(replaying && (view.liveAt() == null || view.startAt().equals(view.liveAt()))
                || !replaying && view.liveAt() != null && !view.pendingEvents());
        step.setDisable(replaying && view.liveAt() == null || !replaying && view.liveAt() != null && !view.pendingEvents());
        back.setDisable(view.liveAt() == null);
    }

    private Occupancy occupancy(Iterable<String> spots) {
        int capacity = 0;
        int parked = 0;
        int reserved = 0;
        int unavailable = 0;
        for (String spot : spots) {
            capacity++;
            switch (view.states().getOrDefault(spot, SpotStatus.UNAVAILABLE)) {
                case OCCUPIED -> parked++;
                case PENDING -> reserved++;
                case UNAVAILABLE -> unavailable++;
                case AVAILABLE -> { }
            }
        }
        return new Occupancy(capacity, parked, reserved, unavailable);
    }

    private String zoneLevel(Occupancy count) {
        if (count.atLeast(airport.settings().allocationStopPercent())) return "Restricted";
        if (count.atLeast(airport.settings().occupancyWarningPercent())) return "Warning";
        return "Open";
    }

    private static String statusText(SpotStatus state) {
        return switch (state) {
            case AVAILABLE -> "Free";
            case PENDING -> "Assigned / en route";
            case OCCUPIED -> "Parked";
            case UNAVAILABLE -> "Unavailable";
        };
    }

    private void close() {
        closed = true;
        polling.stop();
        pulse.stop();
        worker.execute(this::closePlayback);
        worker.shutdown();
    }

    private void closePlayback() {
        if (playback != null) {
            try {
                playback.close();
            } catch (SQLException ignored) {
                // A lost database connection already released the simulation lock.
            } finally {
                playback = null;
            }
        }
    }

    private static Label sectionTitle(String text) {
        var label = new Label(text);
        label.getStyleClass().add("section-title");
        return label;
    }

    private static Node detailLine(String name, String value) {
        var label = new Label(value);
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(label, Priority.ALWAYS);
        var key = new Label(name);
        key.setMinWidth(74);
        key.getStyleClass().add("muted");
        var row = new HBox(8, key, label);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("detail-line");
        return row;
    }

    private static void departedStyle(Label value) {
        value.getStyleClass().add("movement-value");
    }

    private static Node movementMetric(String title, Label count) {
        var label = new Label(title);
        label.getStyleClass().add("caption");
        return new VBox(3, label, count);
    }

    private static VBox sectionCard(String name, Node content) {
        var label = sectionTitle(name);
        label.setMaxWidth(Double.MAX_VALUE);
        label.getStyleClass().add("card-heading");
        return card(label, content);
    }

    private static VBox card(Node... nodes) {
        var result = new VBox(12, nodes);
        result.getStyleClass().add("card");
        return result;
    }

    private static ScrollPane scroll(Node content) {
        var result = new ScrollPane(content);
        result.setFitToWidth(true);
        result.setPannable(false);
        return result;
    }

    private static HBox columns(Node main, Node sidebar) {
        var result = new HBox(14, main, sidebar);
        HBox.setHgrow(main, Priority.ALWAYS);
        result.setPadding(new Insets(16, 20, 16, 20));
        return result;
    }

    private static Region stretch() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private static Node legend() {
        var bar = new FlowPane(14, 7);
        bar.setPadding(new Insets(6, 0, 0, 0));
        bar.getChildren().addAll(key("Free", "free"), key("En route", "reserved"), key("Parked", "parked"),
                key("Unavailable", "unavailable"), key("Unauthorized", "unauthorized"), key("Overtime", "overtime"),
                new Label("Lane traffic  ·  Green low  /  Amber moderate  /  Red high"));
        return bar;
    }

    private static Node key(String title, String style) {
        var swatch = new Region();
        swatch.getStyleClass().addAll("swatch", style);
        var row = new HBox(5, swatch, new Label(title));
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    record Occupancy(int capacity, int parked, int reserved, int unavailable) {
        double ratio() { return capacity == 0 ? 0 : parked / (double) capacity; }
        int percent() { return (int) Math.round(100 * ratio()); }
        int pressurePercent() { return capacity == 0 ? 0 : (int) (100L * (parked + reserved) / capacity); }
        boolean atLeast(int threshold) { return capacity > 0 && 100L * (parked + reserved) >= (long) capacity * threshold; }
    }

    private record Request(long seconds, boolean step) {
        private static final Request REFRESH = new Request(0, false);
        private static final Request STEP = new Request(0, true);
    }
    private record Speed(double multiplier) {
        @Override public String toString() { return String.format(Locale.ROOT, "%s×",
                multiplier == (int) multiplier ? Integer.toString((int) multiplier) : Double.toString(multiplier)); }
    }
    private record LaneGroup(String label, List<ParkingLane> lanes) {
        @Override public String toString() { return label; }
    }
    private record VehicleRow(String spotId, SimulationView.Assignment assignment) {
        @Override public String toString() {
            return assignment.plate() + "   ·   " + spotId + "   ·   " + statusText(assignment.status());
        }
    }
    private enum Screen { OVERVIEW, ZONE, REPLAY, BILLS }
    private enum Category {
        STANDARD("Standard cars"), MOTORCYCLE("Motorcycles"), AIRPORT("Airport staff"),
        AIRLINE("Airline staff"), COMMERCIAL("Commercial"), LONG_TERM("Long-term");
        private final String label;
        Category(String label) { this.label = label; }
        static Category of(ParkingSpot spot) {
            return switch (spot.spotType()) {
                case GENERAL -> spot.vehicleType() == VehicleType.MOTORCYCLE ? MOTORCYCLE : STANDARD;
                case AIRPORT_EMPLOYEE_RESERVED -> AIRPORT;
                case AIRLINE_STAFF_RESERVED -> AIRLINE;
                case COMMERCIAL -> COMMERCIAL;
                case LONG_TERM -> LONG_TERM;
            };
        }
    }
}
