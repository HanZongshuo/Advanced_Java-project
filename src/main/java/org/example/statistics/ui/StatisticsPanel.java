/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.statistics.ui;

import static org.example.statistics.ParkingStatistics.*;
import java.math.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.chart.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import org.example.statistics.StatisticsService;

public final class StatisticsPanel extends BorderPane implements AutoCloseable {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TICK = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneOffset.UTC);
    private final StatisticsService service;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().daemon().name("parking-statistics").unstarted(r));
    private final ComboBox<Run> runs = new ComboBox<>();
    private final ComboBox<String> zones = new ComboBox<>();
    private final ChoiceBox<OccupancyPeriod> occupancyPeriod = new ChoiceBox<>();
    private final ChoiceBox<VisitPeriod> visitPeriod = new ChoiceBox<>();
    private final DatePicker from = new DatePicker(), through = new DatePicker();
    private final Button generate = new Button("Generate report"), dates = new Button("Use run dates");
    private final Label feedback = new Label("Choose Statistics to load recorded runs."), snapshot = new Label();
    private final Label occupancyValue = new Label("—"), capacity = new Label(), visitValue = new Label("—"),
            entryValue = new Label("—"), entryCount = new Label(), exitValue = new Label("—"), exitCount = new Label();
    private final NumberAxis timeAxis = new NumberAxis(), percentAxis = new NumberAxis(0, 100, 20);
    private final LineChart<Number, Number> occupancyChart = new LineChart<>(timeAxis, percentAxis);
    private final BarChart<String, Number> visitsChart = new BarChart<>(new CategoryAxis(), new NumberAxis());
    private final TableView<Occupancy> occupancyTable = new TableView<>();
    private final TableView<Visit> visitTable = new TableView<>();
    private final TableView<Travel> travelTable = new TableView<>();
    private final VBox filters;
    private long ticket;
    private boolean busy, closed, updating;

    public StatisticsPanel(StatisticsService service) {
        this.service = service; setPadding(new Insets(18, 24, 18, 24)); getStyleClass().add("statistics-panel");
        getStylesheets().add(StatisticsPanel.class.getResource("/statistics-dashboard.css").toExternalForm());
        var heading = new Label("Parking analytics"); heading.getStyleClass().add("statistics-page-title");
        var note = new Label("Explore occupancy, terminal visits and completed journeys."); note.getStyleClass().add("muted");
        var reportTag = new Label("READ-ONLY REPORTS"); reportTag.getStyleClass().add("statistics-page-tag");
        var headingSpace = new Region(); HBox.setHgrow(headingSpace, Priority.ALWAYS);
        var identity = new HBox(14, new VBox(3, heading, note), headingSpace, reportTag); identity.setAlignment(Pos.CENTER_LEFT);
        runs.setId("statistics-run"); runs.setPrefWidth(110); zones.setId("statistics-zone"); zones.setPrefWidth(125);
        zones.getItems().add("All zones"); zones.getSelectionModel().selectFirst();
        from.setId("statistics-from"); from.setPromptText("From UTC date"); from.setPrefWidth(150);
        through.setId("statistics-through"); through.setPromptText("Through UTC date"); through.setPrefWidth(150);
        var dateConverter = new StringConverter<LocalDate>() {
            @Override public String toString(LocalDate value) { return value == null ? "" : value.toString(); }
            @Override public LocalDate fromString(String value) { return value == null || value.isBlank() ? null : LocalDate.parse(value.strip()); }
        };
        from.setConverter(dateConverter); through.setConverter(dateConverter);
        occupancyPeriod.getItems().setAll(OccupancyPeriod.values()); occupancyPeriod.getSelectionModel().selectFirst(); occupancyPeriod.setId("occupancy-period");
        visitPeriod.getItems().setAll(VisitPeriod.values()); visitPeriod.getSelectionModel().selectFirst(); visitPeriod.setId("visit-period");
        generate.setId("generate-statistics"); dates.setId("statistics-run-dates");
        generate.getStyleClass().add("statistics-primary"); occupancyPeriod.setPrefWidth(85); visitPeriod.setPrefWidth(85);
        var filterRow = new FlowPane(10, 8, field("Simulation run", runs), field("Zone", zones), field("From (UTC)", from),
                field("Through (UTC)", through), field("Occupancy buckets", occupancyPeriod), field("Visits grouped by", visitPeriod),
                field("Report", new HBox(8, generate, dates)));
        filters = new VBox(filterRow); filters.getStyleClass().add("statistics-filters");
        var metrics = new HBox(12, metric("Average parked occupancy", occupancyValue, capacity),
                metric("Terminal visits (vehicles)", visitValue, new Label("Admitted arrivals in this period")),
                metric("Entry → bay", entryValue, entryCount), metric("Bay → exit passage", exitValue, exitCount));
        snapshot.setWrapText(true); snapshot.getStyleClass().add("statistics-snapshot");
        feedback.setWrapText(true); feedback.getStyleClass().add("statistics-feedback");
        var top = new VBox(9, identity, filters, metrics, snapshot, feedback); top.setPadding(new Insets(0, 0, 10, 0)); setTop(top);
        timeAxis.setLabel("Virtual time (UTC)"); timeAxis.setForceZeroInRange(false);
        timeAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override public String toString(Number value) { return TICK.format(Instant.ofEpochSecond(value.longValue())); }
            @Override public Number fromString(String value) { throw new UnsupportedOperationException(); }
        });
        percentAxis.setLabel("Occupancy (%)");
        occupancyChart.setAnimated(false); occupancyChart.setCreateSymbols(false); occupancyChart.setLegendVisible(false); occupancyChart.setMinHeight(100);
        occupancyChart.setId("occupancy-history-chart");
        visitsChart.setAnimated(false); visitsChart.setLegendVisible(false); visitsChart.setMinHeight(100); visitsChart.setId("terminal-visits-chart");
        visitsChart.getXAxis().setLabel("Terminal / hall"); visitsChart.getYAxis().setLabel("Admitted vehicle visits");
        column(occupancyTable, "From (UTC)", 165, r -> time(r.start()));
        column(occupancyTable, "Until (UTC)", 165, r -> time(r.end()));
        column(occupancyTable, "Avg. occupancy", 110, r -> percentage(r.percent()));
        column(occupancyTable, "Peak bays", 85, r -> Long.toString(r.peak()));
        column(occupancyTable, "Bay-hours", 105, r -> BigDecimal.valueOf(r.occupiedSeconds()).divide(BigDecimal.valueOf(3600), 4, RoundingMode.HALF_UP).toPlainString());
        column(visitTable, "UTC period", 170, Visit::period); column(visitTable, "Terminal / hall", 200, Visit::terminal);
        column(visitTable, "Admitted vehicle visits", 190, r -> Long.toString(r.count()));
        column(travelTable, "Completion date (UTC)", 190, Travel::period);
        column(travelTable, "Entry → bay samples", 170, r -> Long.toString(r.parkedSamples()));
        column(travelTable, "Average entry → bay", 190, r -> seconds(r.entryAverage()));
        column(travelTable, "Bay → exit samples", 170, r -> Long.toString(r.exitedSamples()));
        column(travelTable, "Average bay → exit", 190, r -> seconds(r.exitAverage()));
        occupancyTable.setMinHeight(95); visitTable.setMinHeight(95);
        var occupancy = new SplitPane(exhibit("Occupancy over time", "Actual parked vehicles", occupancyChart),
                exhibit("Occupancy breakdown", "One row per hour or day", occupancyTable));
        occupancy.setOrientation(Orientation.HORIZONTAL); occupancy.setDividerPositions(.42); occupancy.getStyleClass().add("statistics-split");
        var visits = new SplitPane(exhibit("Visits by terminal", "Admitted vehicle sessions", visitsChart),
                exhibit("Terminal visit breakdown", "Daily or monthly totals", visitTable));
        visits.setOrientation(Orientation.HORIZONTAL); visits.setDividerPositions(.42); visits.getStyleClass().add("statistics-split");
        var travelNote = new Label("Completed trips only. Entry → bay is grouped by actual parking confirmation; bay → exit is grouped by actual barrier passage. Exit duration includes payment waiting. Pending trips are excluded.");
        travelNote.setWrapText(true); travelNote.getStyleClass().add("muted");
        var travelDetails = exhibit("Completed journey breakdown", "Duration in seconds, with sample counts", travelTable);
        var travel = new VBox(10, travelNote, travelDetails); travel.getStyleClass().add("statistics-travel"); VBox.setVgrow(travelDetails, Priority.ALWAYS);
        var tabs = new TabPane(new Tab("Occupancy history", occupancy), new Tab("Terminal visits", visits), new Tab("Travel times", travel));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE); tabs.getStyleClass().add("statistics-tabs"); setCenter(tabs);
        var definitions = new Label("Occupancy counts actual bay presence, including recorded wrong-bay intervals; bookings and assigned arrivals are excluded. Capacity means configured bays. Terminal visits count admitted vehicle sessions, not individual passengers. Zone filters use physical bays for occupancy and assigned bays for visits / trip times.");
        definitions.setWrapText(true); definitions.getStyleClass().add("muted");
        var definitionsPane = new TitledPane("How these figures are calculated", definitions); definitionsPane.setExpanded(false); definitionsPane.setAnimated(false);
        var bottom = new VBox(definitionsPane); bottom.setPadding(new Insets(9, 0, 0, 0)); setBottom(bottom);
        generate.setOnAction(e -> generate()); dates.setOnAction(e -> { runDates(); generate(); });
        runs.valueProperty().addListener((obs, old, run) -> { if (!updating && run != null) runDates(); });
        controls(false);
    }

    public void onShown() {
        if (busy || closed) return;
        Long selected = runs.getValue() == null ? null : runs.getValue().id();
        long request = ++ticket; controls(true); feedback.setText("Loading available runs…");
        worker.execute(() -> {
            try {
                Options options = service.options();
                Platform.runLater(() -> {
                    if (closed || request != ticket) return;
                    updating = true; String zone = zones.getValue(); runs.getItems().setAll(options.runs());
                    runs.setValue(options.runs().stream().filter(r -> selected != null && r.id() == selected).findFirst().orElse(options.runs().isEmpty() ? null : options.runs().getFirst()));
                    zones.getItems().setAll("All zones"); zones.getItems().addAll(options.zones());
                    zones.setValue(zones.getItems().contains(zone) ? zone : "All zones"); updating = false; controls(false);
                    if (selected == null || from.getValue() == null || through.getValue() == null) runDates();
                    if (runs.getValue() == null) { feedback.setText("No recorded simulation run. Use Play / Step in the airport dashboard first."); return; }
                    generate();
                });
            } catch (Exception error) { error(request, error); }
        });
    }

    private void runDates() {
        Run run = runs.getValue(); if (run == null) return;
        LocalDate end = Instant.ofEpochSecond(run.at()).atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate start = Instant.ofEpochSecond(run.start()).atZone(ZoneOffset.UTC).toLocalDate();
        if (java.time.temporal.ChronoUnit.DAYS.between(start, end) > 365) start = end.minusDays(365);
        from.setValue(start); through.setValue(end);
        if (java.time.temporal.ChronoUnit.DAYS.between(start, end) >= 31) occupancyPeriod.setValue(OccupancyPeriod.DAY);
    }
    private void generate() {
        if (busy || closed || runs.getValue() == null) return;
        final Request filter;
        try {
            from.commitValue(); through.commitValue();
            filter = new Request(runs.getValue().id(), from.getValue(), through.getValue(), zones.getSelectionModel().getSelectedIndex() <= 0 ? "" : zones.getValue(), occupancyPeriod.getValue(), visitPeriod.getValue());
        } catch (RuntimeException error) { feedback.setText("Invalid filter: " + error.getMessage()); return; }
        long request = ++ticket; controls(true); feedback.setText("Generating a consistent read-only report…");
        worker.execute(() -> {
            try { Report report = service.report(filter); Platform.runLater(() -> { if (!closed && request == ticket) { display(report); controls(false); } }); }
            catch (Exception error) { error(request, error); }
        });
    }
    private void display(Report report) {
        occupancyValue.setText(percentage(report.averageOccupancy())); capacity.setText(report.capacity() + " configured bays · Peak " + report.peak());
        visitValue.setText(Long.toString(report.visits())); entryValue.setText(seconds(report.entryAverage())); entryCount.setText(report.parkedSamples() + " completed parking samples");
        exitValue.setText(seconds(report.exitAverage())); exitCount.setText(report.exitedSamples() + " completed passage samples");
        snapshot.setText("Run #" + report.run().id() + " · Snapshot " + time(report.run().at()) + "\n"
                + (report.occupancy().isEmpty() ? "No elapsed observation interval in this date range." : "Observed window: " + time(report.from()) + " → " + time(report.until()))
                + " · " + (report.request().zone().isEmpty() ? "All zones" : "Zone " + report.request().zone()));
        feedback.setText(report.notes().isEmpty() ? "Saved records only. Generate again to refresh the snapshot." : String.join(" ", report.notes()));
        occupancyTable.getItems().setAll(report.occupancy()); visitTable.getItems().setAll(report.terminals()); travelTable.getItems().setAll(report.travel());
        occupancyChart.getData().clear();
        occupancyChart.setCreateSymbols(report.occupancy().size() <= 48);
        if (!report.occupancy().isEmpty()) {
            timeAxis.setAutoRanging(false); timeAxis.setLowerBound(report.from()); timeAxis.setUpperBound(report.until());
            timeAxis.setTickUnit(Math.max(1, (report.until() - report.from()) / 6.0));
            var series = new XYChart.Series<Number, Number>();
            for (Occupancy row : report.occupancy()) if (row.percent() != null) series.getData().add(new XYChart.Data<>((row.start() + row.end()) / 2.0, row.percent()));
            occupancyChart.getData().add(series);
        }
        visitsChart.getData().clear(); var terminals = new TreeMap<String, Long>();
        report.terminals().forEach(row -> terminals.merge(row.terminal(), row.count(), Long::sum));
        var series = new XYChart.Series<String, Number>(); terminals.forEach((terminal, count) -> series.getData().add(new XYChart.Data<>(terminal, count))); visitsChart.getData().add(series);
    }
    private void error(long request, Exception error) {
        Platform.runLater(() -> { if (!closed && request == ticket) { controls(false); feedback.setText("Report unavailable: " + error.getMessage() + ". Previously displayed results have not been updated."); } });
    }
    private void controls(boolean loading) { busy = loading; filters.setDisable(loading); generate.setDisable(loading || runs.getValue() == null); dates.setDisable(loading || runs.getValue() == null); }
    private static VBox metric(String name, Label value, Label detail) {
        value.getStyleClass().add("statistics-value"); detail.getStyleClass().add("muted"); detail.setWrapText(true);
        var heading = new Label(name); heading.setWrapText(true); heading.getStyleClass().add("statistics-metric-label");
        var box = new VBox(3, heading, value, detail); box.getStyleClass().add("statistics-card"); box.setPrefWidth(300); box.setMinWidth(0); HBox.setHgrow(box, Priority.ALWAYS); return box;
    }
    private static VBox field(String name, javafx.scene.Node control) {
        var label = new Label(name); label.getStyleClass().add("statistics-field-label"); return new VBox(4, label, control);
    }
    private static VBox exhibit(String title, String caption, javafx.scene.Node content) {
        var heading = new Label(title); heading.getStyleClass().add("statistics-exhibit-title");
        var note = new Label(caption); note.getStyleClass().add("muted"); var space = new Region(); HBox.setHgrow(space, Priority.ALWAYS);
        var bar = new HBox(10, heading, space, note); bar.setAlignment(Pos.CENTER_LEFT); bar.getStyleClass().add("statistics-exhibit-heading");
        var box = new VBox(bar, content); box.getStyleClass().add("statistics-exhibit"); VBox.setVgrow(content, Priority.ALWAYS); return box;
    }
    private static <T> void column(TableView<T> table, String title, double width, Function<T, String> value) {
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN); table.setPlaceholder(new Label("No matching completed observations."));
        var column = new TableColumn<T, String>(title); column.setPrefWidth(width); column.setSortable(false);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue()))); table.getColumns().add(column);
    }
    private static String time(long at) { return TIME.format(Instant.ofEpochSecond(at)); }
    private static String percentage(BigDecimal value) { return value == null ? "N/A" : value.setScale(2, RoundingMode.HALF_UP).toPlainString() + "%"; }
    private static String seconds(BigDecimal value) { return value == null ? "No completed samples" : value.toPlainString() + " s"; }
    @Override public void close() { closed = true; ++ticket; worker.shutdownNow(); }
}
