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
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.chart.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import org.example.statistics.StatisticsService;
import org.example.ui.OperationsView;

public final class StatisticsPanel extends BorderPane implements AutoCloseable {
    private static final double SIDE_BY_SIDE_WIDTH = 950;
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
        this.service = service; getStyleClass().addAll("ops-page", "statistics-panel");
        getStylesheets().add(StatisticsPanel.class.getResource("/statistics-dashboard.css").toExternalForm());
        var heading = new Label("Statistics"); heading.getStyleClass().add("gate-page-title");
        runs.setId("statistics-run"); runs.setPrefWidth(320); zones.setId("statistics-zone"); zones.setPrefWidth(140);
        zones.getItems().add("All zones"); zones.getSelectionModel().selectFirst();
        from.setId("statistics-from"); from.setPromptText("YYYY-MM-DD"); from.setPrefWidth(135);
        through.setId("statistics-through"); through.setPromptText("YYYY-MM-DD"); through.setPrefWidth(135);
        var dateConverter = new StringConverter<LocalDate>() {
            @Override public String toString(LocalDate value) { return value == null ? "" : value.toString(); }
            @Override public LocalDate fromString(String value) { return value == null || value.isBlank() ? null : LocalDate.parse(value.strip()); }
        };
        from.setConverter(dateConverter); through.setConverter(dateConverter);
        occupancyPeriod.getItems().setAll(OccupancyPeriod.values()); occupancyPeriod.getSelectionModel().selectFirst(); occupancyPeriod.setId("occupancy-period");
        visitPeriod.getItems().setAll(VisitPeriod.values()); visitPeriod.getSelectionModel().selectFirst(); visitPeriod.setId("visit-period");
        generate.setId("generate-statistics"); dates.setId("statistics-run-dates");
        generate.getStyleClass().add("ops-primary");
        var first = new FlowPane(8, 8, new Label("Run"), runs, zones, new Label("From (UTC)"), from,
                new Label("Through"), through, generate);
        var second = new FlowPane(8, 8, new Label("Occupancy by"), occupancyPeriod,
                new Label("Visits by"), visitPeriod, dates);
        filters = new VBox(4, first, second);
        var metrics = new HBox(12, metric("Average parked occupancy", occupancyValue, capacity),
                metric("Terminal visits", visitValue, new Label("Admitted vehicles")),
                metric("Entry → bay", entryValue, entryCount), metric("Bay → exit passage", exitValue, exitCount));
        snapshot.setWrapText(true); snapshot.getStyleClass().add("statistics-snapshot");
        feedback.setWrapText(true); feedback.getStyleClass().add("statistics-feedback");
        for (Label line : List.of(snapshot, feedback)) {
            line.managedProperty().bind(line.textProperty().isNotEmpty());
        }
        var top = new VBox(4, heading, filters, metrics, snapshot, feedback); top.setPadding(new Insets(0, 0, 4, 0)); setTop(top);
        timeAxis.setLabel("Virtual time (UTC)"); timeAxis.setForceZeroInRange(false);
        timeAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override public String toString(Number value) { return TICK.format(Instant.ofEpochSecond(value.longValue())); }
            @Override public Number fromString(String value) { throw new UnsupportedOperationException(); }
        });
        percentAxis.setLabel("Occupied (%)");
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
        column(visitTable, "Visits", 120, r -> Long.toString(r.count()));
        column(travelTable, "Completion date (UTC)", 190, Travel::period);
        column(travelTable, "Entry → bay samples", 170, r -> Long.toString(r.parkedSamples()));
        column(travelTable, "Average entry → bay", 190, r -> seconds(r.entryAverage()));
        column(travelTable, "Bay → exit samples", 170, r -> Long.toString(r.exitedSamples()));
        column(travelTable, "Average bay → exit", 190, r -> seconds(r.exitAverage()));
        for (var table : List.of(occupancyTable, visitTable, travelTable)) {
            table.getStyleClass().add("gate-table");
            table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        }
        occupancyTable.setMinHeight(95); visitTable.setMinHeight(95);
        var occupancy = reportSplit("Occupancy over time", occupancyChart, "Occupancy breakdown", occupancyTable);
        var visits = reportSplit("Visits by terminal", visitsChart, "Visit breakdown", visitTable);
        widthProperty().addListener((obs, old, width) -> {
            orient(occupancy, width.doubleValue());
            orient(visits, width.doubleValue());
        });
        var travelNote = new Label("Completed trips only. Entry → bay is grouped by actual parking confirmation; bay → exit is grouped by actual barrier passage. Exit duration includes payment waiting. Pending trips are excluded.");
        travelNote.setWrapText(true); travelNote.getStyleClass().add("muted");
        var travelBreakdown = OperationsView.section("Completed journeys", travelTable);
        var travel = new VBox(12, travelNote, travelBreakdown);
        VBox.setVgrow(travelBreakdown, Priority.ALWAYS);
        var tabs = new TabPane(new Tab("Occupancy", occupancy), new Tab("Terminal visits", visits), new Tab("Travel times", travel));
        tabs.getStyleClass().add("ops-tabs"); tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE); setCenter(tabs);
        var definitions = new Label("Occupancy counts actual bay presence, including recorded wrong-bay intervals; bookings and assigned arrivals are excluded. Capacity means configured bays. Terminal visits count admitted vehicle sessions, not individual passengers. Zone filters use physical bays for occupancy and assigned bays for visits / trip times.");
        definitions.setWrapText(true); definitions.getStyleClass().add("muted"); var definitionsPane = new TitledPane("How metrics are counted", definitions);
        definitionsPane.setExpanded(false);
        setBottom(definitionsPane);
        generate.setOnAction(e -> generate()); dates.setOnAction(e -> { runDates(); generate(); });
        runs.valueProperty().addListener((obs, old, run) -> { if (!updating && run != null) runDates(); });
        controls(false);
    }

    private static SplitPane reportSplit(String chartTitle, XYChart<?, ?> chart, String tableTitle, TableView<?> table) {
        var split = new SplitPane(OperationsView.section(chartTitle, chartOrEmpty(chart)), OperationsView.section(tableTitle, table));
        split.getStyleClass().add("statistics-split");
        orient(split, 0);
        return split;
    }

    private static void orient(SplitPane split, double width) {
        boolean wide = width >= SIDE_BY_SIDE_WIDTH;
        Orientation wanted = wide ? Orientation.HORIZONTAL : Orientation.VERTICAL;
        if (split.getOrientation() != wanted) {
            split.setOrientation(wanted);
            split.setDividerPositions(wide ? .42 : .53);
        }
    }

    private static StackPane chartOrEmpty(XYChart<?, ?> chart) {
        var empty = new Label("No data for this selection");
        empty.getStyleClass().add("muted");
        chart.visibleProperty().bind(Bindings.isNotEmpty(chart.getData()));
        chart.managedProperty().bind(chart.visibleProperty());
        empty.visibleProperty().bind(chart.visibleProperty().not());
        var body = new StackPane(chart, empty);
        body.getStyleClass().add("ops-chart");
        body.setMinHeight(100);
        return body;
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
        } catch (RuntimeException error) { feedback.setText("Invalid filter: " + error.getMessage() + ". Previous results are unchanged."); return; }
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
        occupancyTable.getItems().setAll(report.occupancy()); var visitRows = new ArrayList<Visit>();
        var totalsByPeriod = new TreeMap<String, Long>();
        report.terminals().forEach(row -> totalsByPeriod.merge(row.period(), row.count(), Long::sum));
        totalsByPeriod.forEach((period, count) -> visitRows.add(new Visit(period, "All terminals", count)));
        visitRows.addAll(report.terminals());
        visitTable.getItems().setAll(visitRows); travelTable.getItems().setAll(report.travel());
        occupancyChart.getData().clear();
        occupancyChart.setCreateSymbols(report.occupancy().size() <= 48);
        if (!report.occupancy().isEmpty()) {
            timeAxis.setAutoRanging(false); timeAxis.setLowerBound(report.from()); timeAxis.setUpperBound(report.until());
            timeAxis.setTickUnit(Math.max(1, (report.until() - report.from()) / 6.0));
            var series = new XYChart.Series<Number, Number>();
            for (Occupancy row : report.occupancy()) if (row.percent() != null) series.getData().add(new XYChart.Data<>((row.start() + row.end()) / 2.0, row.percent()));
            if (!series.getData().isEmpty()) occupancyChart.getData().add(series);
        }
        visitsChart.getData().clear(); var terminals = new TreeMap<String, Long>();
        report.terminals().forEach(row -> terminals.merge(row.terminal(), row.count(), Long::sum));
        var series = new XYChart.Series<String, Number>();
        terminals.forEach((terminal, count) -> series.getData().add(new XYChart.Data<>(terminal, count)));
        if (!series.getData().isEmpty()) visitsChart.getData().add(series);
    }
    private void error(long request, Exception error) {
        Platform.runLater(() -> { if (!closed && request == ticket) { controls(false); feedback.setText("Report unavailable: " + error.getMessage() + ". Previously displayed results have not been updated."); } });
    }
    private void controls(boolean loading) { busy = loading; filters.setDisable(loading); generate.setDisable(loading || runs.getValue() == null); dates.setDisable(loading || runs.getValue() == null); }
    private static VBox metric(String name, Label value, Label detail) {
        value.getStyleClass().add("statistics-value"); detail.getStyleClass().add("muted"); detail.setWrapText(true);
        var heading = new Label(name);
        heading.setWrapText(true);
        var box = new VBox(3, heading, value, detail);
        box.getStyleClass().add("statistics-card");
        box.setMinWidth(0);
        box.setPrefWidth(300);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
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
