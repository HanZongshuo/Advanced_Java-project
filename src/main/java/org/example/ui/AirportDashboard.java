/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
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
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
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
import org.example.model.ParkingViolation;
import org.example.model.Vehicle.VehicleType;
import org.example.persistence.MysqlAirportRepository;
import org.example.persistence.SimulationView;
import org.example.simulation.GateForecast;
import org.example.simulation.ScenarioSettings;
import org.example.simulation.SimulationRunner;
import org.example.billing.BillingView;

public final class AirportDashboard {
    private static final PseudoClass CURRENT = PseudoClass.getPseudoClass("current");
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
    private final ToggleButton replayTab = new ToggleButton("Replay");
    private final ToggleButton gateTab = new ToggleButton("Gate");
    private final GatePanel gatePanel;
    private final DeparturePanel departurePanel = new DeparturePanel(this::openSettlementForSession);
    private final TabPane gateViews = new TabPane();
    private final MenuButton operations = new MenuButton("Operations");
    private final ToggleGroup navigationTabs = new ToggleGroup();
    private final ScenarioPanel scenarioPanel;
    private final ChoiceBox<Long> replayRuns = new ChoiceBox<>();
    private boolean updatingReplayRuns;
    private final GateForecast gateForecast;
    private final BillingPanel billingPanel = new BillingPanel(() -> request(Request.REFRESH),
            org.example.settlement.AirportExitIntegration.enabled() ? this::openSettlement : null);
    private Stage paymentStage;
    private final org.example.statistics.ui.StatisticsPanel statisticsPanel;
    private final org.example.simulation.demo.DemoMaintenanceService maintenanceService;
    private final org.example.maintenance.ui.MaintenancePanel maintenancePanel;
    private List<org.example.maintenance.Maintenance.Bay> maintenanceAlerts = List.of();
    private final org.example.security.SecurityService securityService;
    private final org.example.security.ui.SecurityPanel securityPanel;
    private List<org.example.security.SecurityOperations.Notice> securityUpdates = List.of();
    private final Label overall = new Label();
    private final Tooltip occupancyTooltip = new Tooltip();
    private final Label recoveryStatus = new Label("Checking saved data...");
    private boolean recoveryStatusInitialized = false;
    private final ProgressBar overallProgress = new ProgressBar(0);
    private final Label overviewCounts = new Label();
    private final Label departingNow = new Label();
    private final Label waitingAtExit = new Label();
    private final Label exitedTotal = new Label();
    private final Label rejectedTotal = new Label();
    private final VBox rejectionFeed = new VBox(6);
    private final VBox zoneExitFeed = new VBox(6);
    private final Label zoneTitle = sectionTitle("");
    private final Label zoneSummary = new Label();
    private final Label laneSummary = new Label();
    private final TextField laneReopens = new TextField();
    private final Label laneClosureStatus = new Label();
    private final Button closeLaneButton = new Button("Close lane");
    private boolean savingLaneClosure;
    private static final DateTimeFormatter REOPEN_INPUT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(java.time.format.ResolverStyle.STRICT).withZone(ZoneOffset.UTC);
    private final VBox categories = new VBox(8);
    private final VBox alerts = new VBox(6);
    private final VBox securityFeed = new VBox(6);
    private List<CaseAlert> shownCases;
    private List<SimulationView.Violation> shownViolations;
    private final ChoiceBox<String> zonePicker = new ChoiceBox<>();
    private final ChoiceBox<LaneGroup> lanePicker = new ChoiceBox<>();
    private final TextField search = new TextField();
    private final ListView<VehicleRow> vehicleList = new ListView<>();
    private final ListView<String> history = new ListView<>();
    private final VBox spotDetails = new VBox(8);

    private final LaneCanvas laneCanvas = new LaneCanvas(this::selectSpot);
    private final ScrollPane laneScroll = scroll(laneCanvas);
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
    private final org.example.time.TimeController simulationClock;

    // Used only by the database worker.
    private SimulationRunner.Playback playback;

    AirportDashboard(AirportConfiguration airport, MysqlAirportRepository repository) {
        this.airport = airport;
        this.repository = repository;
        simulationClock = repository.runtime().newClock();
        statisticsPanel = new org.example.statistics.ui.StatisticsPanel(
                new org.example.statistics.StatisticsService(repository::openConnection, airport.airportId()));
        maintenanceService = new org.example.simulation.demo.DemoMaintenanceService(repository::openConnection, airport.airportId(),
                repository.runtime().maintenance());
        maintenancePanel = new org.example.maintenance.ui.MaintenancePanel(maintenanceService, List.copyOf(airport.zones().keySet()), () -> request(Request.REFRESH));
        securityService = new org.example.security.SecurityService(repository::openConnection, airport.airportId());
        securityPanel = new org.example.security.ui.SecurityPanel(securityService,
                new org.example.security.AccessibilityService(repository::openConnection,airport.airportId()), () -> request(Request.REFRESH));
        gateForecast = new GateForecast(airport);
        gatePanel = new GatePanel(airport, () -> request(Request.REFRESH));
        gateViews.getTabs().setAll(new Tab("Arrivals", gatePanel), new Tab("Departures", departurePanel));
        gateViews.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        gateViews.getStyleClass().add("ops-tabs");
        gateViews.getSelectionModel().selectedIndexProperty().addListener((obs, old, index) -> {
            if (screen == Screen.GATE) request(Request.REFRESH);
        });
        scenarioPanel = new ScenarioPanel(airport, this::saveScenario);
        selectedZone = airport.zones().keySet().iterator().next();
        var initial = new LinkedHashMap<String, SpotStatus>();
        airport.spots().forEach((id, spot) -> initial.put(id, spot.status()));
        view = new SimulationView(null, null, null, false, initial, Map.of(), List.of(),
                SimulationView.ExitFlow.EMPTY, SimulationView.RejectionFlow.EMPTY, Map.of(), SimulationView.SecurityView.EMPTY, Map.of());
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
        Locale.setDefault(Locale.ENGLISH);
        Platform.startup(() -> new AirportDashboard(airport, repository).show(new Stage()));
    }

    void show(Stage stage) {
        var bounds = javafx.stage.Screen.getPrimary().getVisualBounds();
        var scene = new Scene(root, Math.min(1280, bounds.getWidth() - 40),
                Math.min(800, bounds.getHeight() - 80));
        scene.getStylesheets().add(Objects.requireNonNull(
                AirportDashboard.class.getResource("/parking-dashboard.css")).toExternalForm());
        stage.setTitle(airport.airportId() + " Parking");
        stage.setMinWidth(Math.min(1000, bounds.getWidth() - 40));
        stage.setMinHeight(Math.min(680, bounds.getHeight() - 80));
        stage.setResizable(true);
        stage.setScene(scene);
        stage.setOnHidden(event -> close());
        stage.show();
        stage.centerOnScreen();
        request(Request.REFRESH);
        polling.play();
        pulse.play();
    }

    private Node buildHeader() {
        var name = new Label(airport.airportId() + " Parking");
        name.getStyleClass().add("brand");
        attachDetails(name, airport.name());
        var aircraft = new Polygon(0, 12, 11, 13, 23, 0, 30, 0, 24, 13,
                35, 11, 39, 15, 24, 21, 21, 34, 16, 34, 16, 23, 8, 25, 5, 22, 10, 18, 0, 16);
        aircraft.getStyleClass().add("brand-mark");
        var identity = new HBox(9, aircraft, name);
        identity.setAlignment(Pos.CENTER_LEFT);

        overall.getStyleClass().add("metric");
        overviewCounts.getStyleClass().add("caption");
        var occupancyTitle = new Label("Overall occupancy");
        occupancyTitle.getStyleClass().add("occupancy-title");
        overallProgress.setMaxWidth(Double.MAX_VALUE);
        var kpi = new HBox(10, new VBox(3, occupancyTitle, overallProgress, overviewCounts), overall);
        kpi.setAlignment(Pos.CENTER_LEFT);
        kpi.getStyleClass().add("header-kpi");
        occupancyTooltip.setShowDelay(Duration.millis(250));
        Tooltip.install(kpi, occupancyTooltip);
        var navigation = new HBox(6);
        navigation.setAlignment(Pos.CENTER_LEFT);
        var bar = new HBox(16, identity, navigation, stretch(), kpi);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("header");

        overviewTab.setId("overview-tab");
        replayTab.setId("replay-tab");
        gateTab.setId("gate-tab");
        var gateIcon = new javafx.scene.shape.SVGPath();
        gateIcon.setContent("M2 15 V5 H6 V15 Z M6 6 L19 1 L21 4 L6 10 M11 4 L13 7 M16 2 L18 5");
        gateIcon.getStyleClass().add("gate-nav-icon");
        gateTab.setGraphic(gateIcon);
        for (ToggleButton tab : List.of(overviewTab, gateTab, replayTab)) {
            tab.setToggleGroup(navigationTabs);
            tab.getStyleClass().add("nav-tab");
        }
        overviewTab.setOnAction(event -> showScreen(Screen.OVERVIEW));
        gateTab.setOnAction(event -> showScreen(Screen.GATE));
        replayTab.setOnAction(event -> showScreen(Screen.REPLAY));

        operations.setId("operations-menu");
        operations.getStyleClass().addAll("nav-tab", "operations-menu");
        var security = operation("Security", "security-tab", Screen.SECURITY);
        security.setDisable(!org.example.security.SecuritySchema.enabled());
        operations.getItems().setAll(operation("Bills", "billing-tab", Screen.BILLS),
                operation("Statistics", "statistics-tab", Screen.STATISTICS),
                operation("Maintenance", "maintenance-tab", Screen.MAINTENANCE), security,
                operation("User settings", "scenario-tab", Screen.SETTINGS));
        navigation.getChildren().addAll(overviewTab, gateTab, replayTab, operations);
        return bar;
    }

    private MenuItem operation(String label, String id, Screen target) {
        var item = new MenuItem(label);
        item.setId(id);
        item.setOnAction(event -> showScreen(target));
        return item;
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
            simulationClock.reset();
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
        back.setOnAction(event -> seekBy(-60));
        step.managedProperty().bind(step.visibleProperty());

        var speedControls = new HBox(6, new Label("Speed"), speeds);
        speedControls.setAlignment(Pos.CENTER_LEFT);
        var bar = new HBox(8, modeLabel, time, recoveryStatus, stretch(), step, play, speedControls);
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
        departedStyle(waitingAtExit);
        exitedTotal.setId("exited-count");
        departedStyle(exitedTotal);
        rejectedTotal.setId("space-rejected-count");
        departedStyle(rejectedTotal);
        var metrics = new FlowPane(16, 4, movementMetric("Driving to exit", departingNow),
                movementMetric("Waiting at exit", waitingAtExit), movementMetric("Exited this run", exitedTotal),
                movementMetric("No suitable space", rejectedTotal));
        var openDepartures = new Button("View departures");
        openDepartures.getStyleClass().add("departure-shortcut");
        openDepartures.setOnAction(event -> {
            gateViews.getSelectionModel().select(1);
            showScreen(Screen.GATE);
        });
        HBox.setHgrow(metrics, Priority.ALWAYS);
        metrics.setMinWidth(0);
        var movement = new HBox(12, metrics, openDepartures);
        movement.setAlignment(Pos.CENTER_LEFT);
        movement.getStyleClass().add("movement-stats");
        rejectionFeed.setId("space-rejection-feed");
        var summary = card(sectionTitle("Airport map"), movement, airportMap, legend(),
                disclosure("Recent space rejections", rejectionFeed));
        securityFeed.setId("security-alert-feed");
        var sidebar = new VBox(8, sectionCard("Security alerts", securityFeed),
                disclosure("Occupancy by category", categories), disclosure("Device and zone notices", alerts));
        var main = scroll(summary);
        main.setMinWidth(0);
        return columns(main, sidebar(sidebar, 300));
    }

    private Node buildZone() {
        zoneSummary.setWrapText(true);
        zonePicker.getItems().setAll(airport.zones().keySet());
        zonePicker.valueProperty().addListener((obs, previous, selected) -> {
            if (!configuringControls && selected != null) {
                openZone(selected);
            }
        });
        lanePicker.valueProperty().addListener((obs, previous, selected) -> {
            laneReopens.clear();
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
        search.textProperty().addListener((obs, previous, selected) -> {
            if (!configuringControls) renderZone();
        });
        search.setOnAction(event -> filteredSpotIds().stream().findFirst().ifPresent(this::selectSpot));
        var zoneFilter = new HBox(6, new Label("Zone"), zonePicker);
        zoneFilter.setAlignment(Pos.CENTER_LEFT);
        var laneFilter = new HBox(6, new Label("Lane group"), lanePicker);
        laneFilter.setAlignment(Pos.CENTER_LEFT);
        var filters = new FlowPane(10, 6, zoneFilter, laneFilter, search);
        filters.setAlignment(Pos.CENTER_LEFT);

        laneScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        laneScroll.viewportBoundsProperty().addListener((obs, previous, bounds) -> laneCanvas.viewportWidth(bounds.getWidth()));
        VBox.setVgrow(laneScroll, Priority.ALWAYS);
        var main = card(zoneTitle, zoneSummary, laneSummary, filters, laneScroll, legend());

        vehicleList.setPrefHeight(270);
        vehicleList.setPlaceholder(new Label("No assigned vehicles in this view"));
        vehicleList.getSelectionModel().selectedItemProperty().addListener((obs, previous, selected) -> {
            if (!selectingVehicle && selected != null) {
                selectSpot(selected.spotId());
            }
        });
        zoneExitFeed.setId("zone-exit-feed");
        laneReopens.setId("lane-reopens");
        laneReopens.setPromptText("yyyy-MM-dd HH:mm:ss");
        laneReopens.setOnAction(event -> scheduleLaneClosure());
        closeLaneButton.setId("close-lane");
        closeLaneButton.setOnAction(event -> scheduleLaneClosure());
        laneClosureStatus.setId("lane-closure-status");
        laneClosureStatus.setWrapText(true);
        var closure = disclosure("Lane access", new VBox(7, laneClosureStatus,
                new Label("Reopen at (virtual UTC)"), laneReopens, closeLaneButton));
        var detail = new VBox(10, card(spotDetails), disclosure("Assigned vehicles", vehicleList),
                disclosure("Departing from zone", zoneExitFeed), closure);
        main.setMinWidth(0);
        return columns(main, sidebar(detail, 320));
    }

    private Node buildReplay() {
        history.setPlaceholder(new Label("No recorded events for this zone at this time"));
        history.setPrefHeight(330);
        replayZoomButton.setId("replay-zone-lanes");
        replayZoomButton.setOnAction(event -> {
            replayZoom = !replayZoom;
            renderReplay();
        });
        replayLaneScroll = scroll(replayLanes);
        replayLaneScroll.setPrefViewportHeight(395);
        replayLaneScroll.viewportBoundsProperty().addListener((obs, old, bounds) ->
                replayLanes.viewportWidth(bounds.getWidth()));
        replayRuns.setId("replay-run");
        replayRuns.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(Long run) { return run == null ? "" : "Run #" + run; }
            @Override public Long fromString(String text) { throw new UnsupportedOperationException(); }
        });
        replayRuns.valueProperty().addListener((obs, old, selected) -> {
            if (!updatingReplayRuns && screen == Screen.REPLAY) {
                playing = false;
                replayAt = null;
                request(Request.REFRESH);
            }
        });
        var header = new HBox(10, sectionTitle("Historical replay"), replayRuns, stretch(), back, replayZoomButton);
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
        if (modeChange || next == Screen.SETTINGS || next == Screen.STATISTICS || next == Screen.MAINTENANCE || next == Screen.SECURITY) {
            playing = false;
            simulationClock.reset();
            replayAt = next == Screen.REPLAY ? view.liveAt() : null;
            if (next == Screen.REPLAY) {
                updatingReplayRuns = true;
                replayRuns.getSelectionModel().clearSelection();
                updatingReplayRuns = false;
            }
        }
        screen = next;
        var selectedTab = switch (next) {
            case OVERVIEW, ZONE -> overviewTab;
            case REPLAY -> replayTab;
            case GATE -> gateTab;
            default -> null;
        };
        navigationTabs.selectToggle(selectedTab);
        operations.pseudoClassStateChanged(CURRENT, selectedTab == null);
        switch (next) {
            case OVERVIEW -> page.setCenter(overview);
            case ZONE -> page.setCenter(zone);
            case REPLAY -> page.setCenter(replay);
            case GATE -> page.setCenter(gateViews);
            case BILLS -> page.setCenter(billingPanel);
            case STATISTICS -> { page.setCenter(statisticsPanel); statisticsPanel.onShown(); }
            case MAINTENANCE -> { page.setCenter(maintenancePanel); maintenancePanel.refresh(); }
            case SECURITY -> { page.setCenter(securityPanel); securityPanel.refresh(); }
            case SETTINGS -> page.setCenter(scenarioPanel);
        }
        if (modeChange || next == Screen.BILLS || next == Screen.GATE || next == Screen.SETTINGS) {
            request(Request.REFRESH);
        }
        render();
    }

    private void openZone(String zoneId) {
        selectZone(zoneId);
        showScreen(Screen.ZONE);
    }

    private void selectZone(String zoneId) {
        if (!Objects.equals(zoneId, selectedZone) || !Objects.equals(zoneId, zonePicker.getValue())
                || lanePicker.getItems().isEmpty()) {
            selectedZone = zoneId;
            selectedSpot = null;
            search.clear();
            configureLanes();
        }
    }

    private void openSpot(String spotId) {
        for (var region : airport.zones().values()) {
            if (!region.spotIds().contains(spotId)) continue;
            selectZone(region.zoneId());
            var lane = lanePicker.getItems().stream().filter(group -> group.lanes().size() == 1
                    && group.lanes().getFirst().spotIds().contains(spotId)).findFirst();
            configuringControls = true;
            try {
                search.clear();
                lane.ifPresent(lanePicker.getSelectionModel()::select);
                selectedSpot = spotId;
            } finally {
                configuringControls = false;
            }
            showScreen(Screen.ZONE);
            Platform.runLater(() -> {
                if (screen != Screen.ZONE || !spotId.equals(selectedSpot)) return;
                page.applyCss();
                page.layout();
                double height = laneScroll.getViewportBounds().getHeight();
                double scrollable = laneCanvas.getHeight() - height;
                var bounds = laneCanvas.spotBounds(spotId);
                if (bounds != null && scrollable > 0) {
                    double top = bounds.getMinY() - (height - bounds.getHeight()) / 2;
                    laneScroll.setVvalue(Math.clamp(top / scrollable, 0, 1));
                }
            });
            return;
        }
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
        return simulationClock.elapsedSeconds(speeds.getValue().multiplier());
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
        Long target = live ? null : replayAt;
        Long replayRun = live ? null : replayRuns.getValue();
        boolean readDraft = screen == Screen.SETTINGS && !scenarioPanel.loaded();
        boolean keepPlayback = live && playing;
        BillingView.Filter billingFilter = screen == Screen.BILLS ? billingPanel.filter() : null;
        int gateMinutes = screen == Screen.GATE && gateViews.getSelectionModel().getSelectedIndex() == 0
                ? gatePanel.windowMinutes() : 0;
        busy = true;
        worker.execute(() -> {
            SimulationView nextView = null;
            BillingView nextBilling = null;
            GateForecast.Snapshot nextGate = null;
            ScenarioSettings nextDraft = null;
            List<Long> runs = List.of();
            List<org.example.maintenance.Maintenance.Bay> deviceAlerts = List.of();
            List<org.example.security.SecurityOperations.Notice> patrolUpdates = List.of();
            String failure = null;
            try {
                if (live && !recoveryStatusInitialized && playback == null) {
                    playback = repository.openPlayback(airport);
                }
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
                boolean restored = playback != null && playback.isRestoredFromBackup();
                if (!recoveryStatusInitialized && live) {
                    Platform.runLater(() -> {
                        if (!closed && !recoveryStatusInitialized) {
                            recoveryStatus.setText(restored ? "Restored from backup" : "New run");
                            recoveryStatusInitialized = true;
                        }
                    });
                }
                if (!keepPlayback) {
                    closePlayback();
                }
                if (readDraft) nextDraft = repository.readScenarioDraft(airport);
                if (!live) runs = repository.simulationRuns(airport.airportId());
                nextView = repository.readSimulationView(airport.airportId(), target,
                        live ? null : replayRun != null ? replayRun : runs.stream().findFirst().orElse(null));
                if (billingFilter != null) {
                    nextBilling = repository.readBillingView(airport.airportId(), nextView.liveAt(), billingFilter);
                }
                if (gateMinutes > 0) {
                    nextGate = repository.readGateView(gateForecast, gateMinutes);
                }
                if (live && nextView.liveAt() != null && org.example.maintenance.MaintenanceSchema.enabled())
                    deviceAlerts = maintenanceService.page("", "", "CLOSED", 0, 8).bays();
                if (live && nextView.liveAt() != null && org.example.security.SecuritySchema.enabled())
                    patrolUpdates = securityService.notices();
            } catch (Exception error) {
                failure = error.getMessage() == null ? error.toString() : error.getMessage();
                closePlayback();
            }
            SimulationView completed = nextView;
            String message = failure;
            BillingView billingResult = nextBilling;
            GateForecast.Snapshot gateResult = nextGate;
            ScenarioSettings draftResult = nextDraft;
            List<Long> replayResult = runs;
            var deviceResult = deviceAlerts;
            var patrolResult = patrolUpdates;
            Platform.runLater(() -> {
                if (!live && screen == Screen.REPLAY && message == null && !closed
                        && Objects.equals(replayRun, replayRuns.getValue())) {
                    updatingReplayRuns = true;
                    if (!replayRuns.getItems().equals(replayResult)) replayRuns.getItems().setAll(replayResult);
                    Long selected = replayRun != null ? replayRun : replayResult.stream().findFirst().orElse(null);
                    if (!Objects.equals(replayRuns.getValue(), selected)) replayRuns.setValue(selected);
                    updatingReplayRuns = false;
                }
                if (draftResult != null && !closed && !scenarioPanel.loaded()) scenarioPanel.load(draftResult);
                if (!closed && message == null && live) maintenanceAlerts = deviceResult;
                if (!closed && message == null && live) securityUpdates = patrolResult;
                completed(live, target, completed, message);
                if (!closed && message == null && screen == Screen.MAINTENANCE && completed != null && completed.liveAt() != null)
                    maintenancePanel.refreshAt(completed.liveAt());
                if (!closed && message == null && screen == Screen.SECURITY && completed != null && completed.liveAt() != null)
                    securityPanel.refreshAt(completed.liveAt());
                if (!closed && message == null && screen == Screen.BILLS && billingResult != null) {
                    billingPanel.update(billingResult);
                }
                if (!closed && message == null && screen == Screen.GATE && gateResult != null
                        && gatePanel.windowMinutes() == gateMinutes) {
                    gatePanel.update(gateResult);
                }
            });
        });
    }

    private void saveScenario(ScenarioSettings settings, boolean newRun) {
        playing = false;
        worker.execute(() -> {
            String failure = null;
            try {
                closePlayback();
                repository.saveScenarioDraft(airport, settings);
                if (newRun) {
                    try (var started = repository.openPlayback(airport, true)) {
                        // Opening freezes settings and creates the initial plan without advancing time.
                    }
                }
            } catch (Exception error) {
                failure = error.getMessage() == null ? error.toString() : error.getMessage();
            }
            String errorMessage = failure;
            Platform.runLater(() -> {
                if (!closed) {
                    scenarioPanel.ready(errorMessage != null ? errorMessage
                            : newRun ? "New run started." : "Settings saved for the next run.");
                    if (newRun && errorMessage == null) {
                        recoveryStatus.setText("New run");
                        recoveryStatusInitialized = true;
                        showScreen(Screen.OVERVIEW);
                        simulationClock.reset();
                        playing = true;
                        updateControls();
                    }
                    request(Request.REFRESH);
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
        overallProgress.setProgress(total.ratio());
        overviewCounts.setText(String.format("%,d / %,d parked", total.parked(), total.capacity()));
        String occupancyDetails = String.format("%,d arriving · %,d booked · %,d unavailable",
                total.reserved(), total.booked(), total.unavailable());
        occupancyTooltip.setText(occupancyDetails);
        overall.setAccessibleHelp(occupancyDetails);
        if (screen == Screen.OVERVIEW) {
            renderOverview(zones);
        } else if (screen == Screen.ZONE) {
            renderZone();
        } else if (screen == Screen.GATE) {
            departurePanel.update(view.exitFlow(), view.shownAt());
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
        waitingAtExit.setText(String.format("%,d", flow.waiting().size()));
        renderSpaceRejections(view.rejectionFlow());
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
        renderSecurity();
        alerts.getChildren().clear();
        if (maintenanceAlerts.isEmpty()) alerts.getChildren().add(new Label("Devices · No active maintenance alerts"));
        for (var bay : maintenanceAlerts) {
            var label = new Label(bay.spot() + " · " + bay.access() + "\n" + bay.message());
            label.setWrapText(true);
            label.getStyleClass().add(!bay.cameraOk() || !bay.sensorOk() ? "alert-restricted" : "alert-warning");
            alerts.getChildren().add(label);
        }
        boolean found = false;
        for (var entry : zones.entrySet()) {
            var count = entry.getValue();
            int delay = trafficDelay(count);
            boolean warning = count.atLeast(airport.settings().occupancyWarningPercent());
            if (warning || delay >= 30) {
                boolean restricted = count.atLeast(airport.settings().allocationStopPercent());
                String status = restricted ? "Restricted" : warning ? "Occupancy warning" : "Congestion";
                var line = new Label("Zone " + entry.getKey() + "  ·  " + status + "  ·  "
                        + count.pressurePercent() + "% load  ·  +" + delay + " s to bay");
                line.setWrapText(true);
                line.getStyleClass().add(restricted ? "alert-restricted" : "alert-warning");
                alerts.getChildren().add(line);
                found = true;
            }
        }
        if (!found) {
            alerts.getChildren().add(new Label("Zone occupancy  ·  No active warnings"));
        }
    }

    private void renderSecurity() {
        var cases = securityUpdates.stream().map(CaseAlert::from).distinct().toList();
        var violations = view.security().notices().stream().map(SimulationView.SecurityNotice::violation).distinct().toList();
        // Keep the controls in place while the clock refreshes, so hovering and keyboard focus stay stable.
        if (cases.equals(shownCases) && violations.equals(shownViolations)) return;
        shownCases = cases;
        shownViolations = violations;
        securityFeed.getChildren().clear();
        for (var violation : violations) {
            boolean wrongParking = violation.type() == ParkingViolation.UNAUTHORIZED_PARKING;
            String spot = violation.observedSpot() != null ? violation.observedSpot() : violation.assignedSpot();
            String title = violation.type().label() + " · " + violation.plate();
            String details = (spot == null ? "" : "Reported bay: " + spot + "\n")
                    + (violation.assignedSpot() == null ? "" : "Assigned bay: " + violation.assignedSpot() + "\n")
                    + (wrongParking ? "Potential fine at detection: " : "Recorded fine: ") + penaltyText(violation)
                    + "\n" + CLOCK.format(Instant.ofEpochSecond(violation.detectedAt()));
            String style = wrongParking ? "alert-restricted" : "alert-warning";
            if (spot != null && airport.spots().containsKey(spot)) {
                securityFeed.getChildren().add(alertLink(title, details, style, () -> openSpot(spot)));
            } else {
                var label = new Label(title);
                label.setWrapText(true);
                label.getStyleClass().add(style);
                attachDetails(label, details);
                securityFeed.getChildren().add(label);
            }
        }
        for (var notice : cases) {
            if (notice.type().equals(org.example.security.SecurityOperations.ZONE_OCCUPANCY_WARNING)) {
                securityFeed.getChildren().add(alertLink("Zone " + notice.spot() + " · Occupancy warning",
                        notice.message() + "\n" + CLOCK.format(Instant.ofEpochSecond(notice.at())),
                        "alert-warning", () -> openZone(notice.spot())));
                continue;
            }
            String title = "Case #" + notice.caseId() + " · " + notice.type().replace('_', ' ') + " · " + notice.state();
            String details = notice.spot() + " · " + notice.actor() + "\n" + notice.message()
                    + "\n" + CLOCK.format(Instant.ofEpochSecond(notice.at()));
            securityFeed.getChildren().add(alertLink(title, details, "case-alert", () -> {
                securityPanel.openCase(notice.caseId());
                showScreen(Screen.SECURITY);
            }));
        }
        if (securityFeed.getChildren().isEmpty()) {
            securityFeed.getChildren().add(new Label("No security alerts yet"));
        }
    }

    private static Button alertLink(String title, String details, String style, Runnable open) {
        var button = new Button(title);
        button.setWrapText(true);
        button.setAlignment(Pos.CENTER_LEFT);
        button.setMaxWidth(Double.MAX_VALUE);
        button.getStyleClass().addAll("alert-link", style);
        attachDetails(button, details);
        button.setOnAction(event -> open.run());
        return button;
    }

    private static void attachDetails(Control control, String details) {
        var tooltip = new Tooltip(details);
        tooltip.setShowDelay(Duration.millis(250));
        tooltip.setShowDuration(Duration.seconds(15));
        tooltip.setWrapText(true);
        tooltip.setMaxWidth(360);
        control.setTooltip(tooltip);
        control.setAccessibleHelp(details);
    }

    private static String penaltyText(SimulationView.Violation violation) {
        return violation.currency() + " " + violation.penalty().toPlainString();
    }

    private ParkingLane selectedLane() {
        var group = lanePicker.getValue();
        return group != null && group.lanes().size() == 1 ? group.lanes().getFirst() : null;
    }

    private void renderLaneClosure() {
        var lane = selectedLane();
        boolean available = lane != null && view.liveAt() != null && !savingLaneClosure;
        laneReopens.setDisable(!available);
        closeLaneButton.setDisable(!available);
        if (savingLaneClosure) return;
        Long reopens = lane == null ? null : view.laneClosures().get(lane.laneId());
        closeLaneButton.setText(reopens == null ? "Close lane" : "Update reopening time");
        if (lane == null) {
            laneClosureStatus.setText("Select an individual lane in the Lane group dropdown.");
        } else if (view.liveAt() == null) {
            laneClosureStatus.setText("Start the simulation to schedule a closure.");
        } else {
            laneClosureStatus.setText(reopens == null ? lane.laneId() + " is open"
                    : lane.laneId() + " closed until " + REOPEN_INPUT.format(Instant.ofEpochSecond(reopens)) + " UTC");
            if (laneReopens.getText().isBlank() && !laneReopens.isFocused()) {
                laneReopens.setText(REOPEN_INPUT.format(Instant.ofEpochSecond(reopens == null ? view.liveAt() + 1800 : reopens)));
            }
        }
    }

    private void scheduleLaneClosure() {
        var lane = selectedLane();
        if (lane == null || view.liveAt() == null || savingLaneClosure) return;
        long reopens;
        try {
            reopens = java.time.LocalDateTime.parse(laneReopens.getText().strip(), REOPEN_INPUT).toEpochSecond(ZoneOffset.UTC);
            if (reopens <= view.liveAt()) {
                issue.setText("Reopening must be after the current virtual time");
                return;
            }
        } catch (java.time.format.DateTimeParseException error) {
            issue.setText("Use yyyy-MM-dd HH:mm:ss for the virtual reopening time");
            return;
        }
        savingLaneClosure = true;
        laneClosureStatus.setText("Saving closure for " + lane.laneId() + "…");
        renderLaneClosure();
        worker.execute(() -> {
            String error = null;
            try {
                if (playback == null) {
                    try (var paused = repository.openPlayback(airport)) {
                        paused.closeLane(lane.laneId(), reopens);
                    }
                } else {
                    playback.closeLane(lane.laneId(), reopens);
                }
            } catch (Exception failure) {
                error = failure.getMessage() == null ? failure.toString() : failure.getMessage();
            }
            String result = error;
            Platform.runLater(() -> {
                if (closed) return;
                savingLaneClosure = false;
                if (result == null) {
                    laneReopens.clear();
                    request(Request.REFRESH);
                } else {
                    renderLaneClosure();
                    issue.setText(result);
                }
            });
        });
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
        var waiting = flow.waiting().stream().filter(vehicle -> spotIds.contains(vehicle.spotId())).toList();
        var recent = flow.recent().stream().filter(vehicle -> spotIds.contains(vehicle.spotId())).toList();
        zoneSummary.setText(String.format("%,d parked / %,d spaces   ·   %,d arriving   ·   %,d booked   ·   %,d to exit"
                        + "   ·   %s   ·   +%d s to bay   ·   %s",
                count.parked(), count.capacity(), count.reserved(), count.booked(), leavingZone.size() + waiting.size(), zoneLevel(count),
                trafficDelay(count), String.join(", ", layout.terminalIds().stream().sorted().toList())));
        var group = lanePicker.getValue();
        var laneCount = occupancy(group.lanes().stream().flatMap(l -> l.spotIds().stream()).toList());
        laneSummary.setText(String.format(Locale.ROOT, "Selected lanes: %d / %d parked (%.1f%%) · %d arriving",
                laneCount.parked(), laneCount.capacity(), laneCount.capacity() == 0 ? 0.0 : 100.0 * laneCount.parked() / laneCount.capacity(), laneCount.reserved()));
        updateExitFeed(zoneExitFeed, leavingZone, waiting, recent);
        if (selectedSpot != null && !layout.spotIds().contains(selectedSpot)) {
            selectedSpot = null;
        }
        renderLaneClosure();
        laneCanvas.setSpotTooltip(this::spotTooltip);
        laneCanvas.show(lanePicker.getValue().lanes(), view.states(), search.getText(), selectedSpot, view.laneClosures());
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

    private void renderSpaceRejections(SimulationView.RejectionFlow flow) {
        rejectedTotal.setText(String.format("%,d", flow.total()));
        rejectionFeed.getChildren().clear();
        for (SimulationView.RejectedArrival arrival : flow.recent()) {
            var status = new Label("Rejected");
            status.getStyleClass().add("alert-restricted");
            var identity = new Label(arrival.plate() + "  ·  " + arrival.vehicle());
            var timestamp = new Label(CLOCK.format(Instant.ofEpochSecond(arrival.arrivedAt())));
            timestamp.getStyleClass().add("muted");
            var row = new HBox(10, status, identity, stretch(), timestamp);
            row.getStyleClass().add("exit-row");
            row.setAlignment(Pos.CENTER_LEFT);
            rejectionFeed.getChildren().add(row);
        }
        if (flow.recent().isEmpty()) {
            var empty = new Label("No vehicles rejected for lack of a suitable space");
            empty.getStyleClass().add("muted");
            rejectionFeed.getChildren().add(empty);
        }
    }

    private void updateExitFeed(VBox feed, List<SimulationView.Departure> leaving,
            List<SimulationView.Departure> waiting, List<SimulationView.Departure> recent) {
        feed.getChildren().clear();
        waiting.stream().limit(4).forEach(departure -> feed.getChildren().add(departureLine(departure)));
        leaving.stream().limit(4).forEach(departure -> feed.getChildren().add(departureLine(departure)));
        recent.stream().limit(4).forEach(departure -> feed.getChildren().add(departureLine(departure)));
        if (feed.getChildren().isEmpty()) {
            var empty = new Label("No exit activity at this time");
            empty.getStyleClass().add("muted");
            feed.getChildren().add(empty);
        }
    }

    private static Node departureLine(SimulationView.Departure departure) {
        var status = new Label(departure.stage().label());
        status.getStyleClass().add(switch (departure.stage()) {
            case DRIVING -> "flow-en-route";
            case WAITING -> "alert-warning";
            case EXITED -> "flow-exited";
        });
        var identity = new Label(departure.plate() + "  ·  " + departure.spotId());
        var timestamp = new Label((departure.stage() == SimulationView.ExitStage.DRIVING ? "ETA " : "") + EVENT_TIME.format(Instant.ofEpochSecond(departure.exitAt())));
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

    private SimulationView.Assignment assignmentAt(String id) {
        var violation = view.security().activeSpots().get(id);
        if (violation != null && violation.type() == org.example.model.ParkingViolation.UNAUTHORIZED_PARKING) {
            var actual = view.assignments().get(violation.assignedSpot());
            if (actual != null && actual.plate().equals(violation.plate())) return actual;
            return null;
        }
        return view.assignments().get(id);
    }

    private String spotTooltip(String id) {
        var bay = airport.spots().get(id);
        if (bay == null) return id;
        var text = new StringBuilder(id).append("\n").append(statusText(view.states().getOrDefault(id, bay.status())))
                .append("\nCategory: ").append(Category.of(bay).label);
        var a = assignmentAt(id);
        if (a != null) text.append("\nPlate: ").append(a.plate()).append("\nUser: ").append(a.userId())
                .append(" · ").append(a.category()).append("\nDestination: ").append(a.terminal())
                .append(a.flight() == null ? "" : " · " + a.flight())
                .append("\nSubscription: ").append(a.subscription() == null ? "—" : a.subscription());
        var v = view.security().activeSpots().get(id);
        if (v != null) text.append("\nViolation: ").append(v.type().label()).append("\nObserved plate: ").append(v.plate())
                .append("\nAssigned bay: ").append(v.assignedSpot()).append("\n")
                .append(v.type() == ParkingViolation.UNAUTHORIZED_PARKING ? "Potential fine: " : "Penalty: ")
                .append(penaltyText(v));
        if (a != null && a.status() == SpotStatus.OCCUPIED
                && (v == null || v.type() != ParkingViolation.UNAUTHORIZED_PARKING)) {
            var waived = view.security().waivedParking().get(id);
            boolean matched = waived != null && Objects.equals(waived.plate(), a.plate());
            text.append("\nWrong-parking fine: CNY 0.00");
            if (matched) text.append(" (Waived)");
        }
        return text.toString();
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
        var violation = view.security().activeSpots().get(selectedSpot);
        if (violation != null) {
            spotDetails.getChildren().addAll(detailLine("Violation", violation.type().label()),
                    detailLine("Observed plate", violation.plate()),
                    detailLine("Assigned bay", violation.assignedSpot()),
                    detailLine(violation.type() == ParkingViolation.UNAUTHORIZED_PARKING ? "Potential fine" : "Penalty",
                            penaltyText(violation)));
        }
        var booking = view.bookings().get(selectedSpot);
        if (booking != null) {
            spotDetails.getChildren().addAll(detailLine("Booked for", booking.plate()),
                    detailLine("User", booking.userId()),
                    detailLine("Expected at gate", CLOCK.format(Instant.ofEpochSecond(booking.arrivalAt()))));
        }
        var assignment = assignmentAt(selectedSpot);
        if (assignment == null) {
            return;
        }
        spotDetails.getChildren().addAll(
                detailLine("Vehicle", assignment.plate() + (assignment.electric() ? " · EV" : "")),
                detailLine("User", assignment.userId() + " · " + assignment.category().replace('_', ' ')),
                detailLine("Destination", assignment.terminal()),
                detailLine("Subscription", assignment.subscription() == null ? "—" : assignment.subscription()
                        + (assignment.subscriptionValid() ? " · Valid" : " · Ineligible")));
        if (assignment.flight() != null) {
            spotDetails.getChildren().addAll(detailLine("Flight", assignment.flight() + " · " + assignment.direction()),
                    detailLine("Flight time", CLOCK.format(Instant.ofEpochSecond(assignment.flightAt()))));
        }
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
            replayLanes.show(lanes, view.states(), "", replaySpot, view.laneClosures());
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
        step.setVisible(!playing);
        step.setDisable(replaying && view.liveAt() == null || !replaying && view.liveAt() != null && !view.pendingEvents());
        back.setDisable(view.liveAt() == null);
    }

    private Occupancy occupancy(Iterable<String> spots) {
        int capacity = 0;
        int parked = 0;
        int reserved = 0;
        int booked = 0;
        int unavailable = 0;
        for (String spot : spots) {
            capacity++;
            switch (view.states().getOrDefault(spot, SpotStatus.UNAVAILABLE)) {
                case OCCUPIED, UNAUTHORIZED, OVERTIME -> parked++;
                case PENDING -> reserved++;
                case BOOKED -> booked++;
                case UNAVAILABLE -> unavailable++;
                case AVAILABLE -> { }
            }
        }
        return new Occupancy(capacity, parked, reserved, unavailable, booked);
    }

    private int trafficDelay(Occupancy count) {
        return airport.settings().entryDelaySeconds(count.capacity(), count.parked(), count.reserved());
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
            case BOOKED -> "Booked";
            case OCCUPIED -> "Parked";
            case UNAUTHORIZED -> "Unauthorized parking";
            case OVERTIME -> "Overtime";
            case UNAVAILABLE -> "Unavailable";
        };
    }

    private void close() {
        closed = true;
        if (paymentStage != null) paymentStage.close();
        statisticsPanel.close();
        maintenancePanel.close();
        securityPanel.close();
        polling.stop();
        pulse.stop();
        worker.execute(this::closePlayback);
        worker.shutdown();
    }

    private void openSettlement(org.example.billing.Invoice invoice) {
        openSettlementForSession(invoice == null ? null : invoice.context().sessionId());
    }

    private void openSettlementForSession(Long session) {
        if (replayAt != null) { issue.setText("Return to live mode before opening payment."); return; }
        if (view.liveAt() == null) { issue.setText("Start the airport simulation before opening payment."); return; }
        playing = false; play.setText("Play");
        if (paymentStage != null) paymentStage.close();
        paymentStage = org.example.settlement.ui.SettlementApp.openPayment(root.getScene().getWindow(),
                repository::openConnection, airport.airportId(), repository.runtime().payments(), session,
                () -> request(Request.REFRESH));
        paymentStage.addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, event -> request(Request.REFRESH));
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
        return new VBox(1, label, count);
    }

    private static TitledPane disclosure(String label, Node content) {
        var pane = new TitledPane(label, content);
        pane.setAnimated(false);
        pane.setExpanded(false);
        pane.getStyleClass().add("dashboard-disclosure");
        return pane;
    }

    private static VBox sectionCard(String name, Node content) {
        var label = sectionTitle(name);
        label.setMaxWidth(Double.MAX_VALUE);
        label.getStyleClass().add("card-heading");
        return card(label, content);
    }

    private static VBox card(Node... nodes) {
        var result = new VBox(9, nodes);
        result.getStyleClass().add("card");
        return result;
    }

    private static ScrollPane scroll(Node content) {
        var result = new ScrollPane(content);
        result.setFitToWidth(true);
        result.setPannable(false);
        return result;
    }

    private static ScrollPane sidebar(VBox content, double width) {
        content.setMinWidth(0);
        var result = scroll(content);
        result.setPrefWidth(width);
        result.setMinWidth(280);
        result.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return result;
    }

    private static HBox columns(Node main, Node sidebar) {
        var result = new HBox(12, main, sidebar);
        HBox.setHgrow(main, Priority.ALWAYS);
        result.setPadding(new Insets(12, 16, 12, 16));
        return result;
    }

    private static Region stretch() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private static Node legend() {
        var bar = new FlowPane(10, 5);
        bar.getChildren().addAll(key("Free", "free"), key("Booked", "booked"), key("En route", "reserved"), key("Parked", "parked"),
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

    record Occupancy(int capacity, int parked, int reserved, int unavailable, int booked) {
        double ratio() { return capacity == 0 ? 0 : parked / (double) capacity; }
        int percent() { return (int) Math.round(100 * ratio()); }
        int pressurePercent() { return capacity == 0 ? 0 : (int) (100L * (parked + reserved + booked) / capacity); }
        boolean atLeast(int threshold) {
            return capacity > 0 && 100L * (parked + reserved + booked) >= (long) capacity * threshold;
        }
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
    private record CaseAlert(long caseId, long at, String type, String actor, String spot, String state, String message) {
        private static CaseAlert from(org.example.security.SecurityOperations.Notice notice) {
            return new CaseAlert(notice.caseId(), notice.at(), notice.type(), notice.actor(),
                    notice.spot(), notice.state(), notice.message());
        }
    }

    private enum Screen { OVERVIEW, ZONE, REPLAY, GATE, BILLS, STATISTICS, MAINTENANCE, SECURITY, SETTINGS }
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
