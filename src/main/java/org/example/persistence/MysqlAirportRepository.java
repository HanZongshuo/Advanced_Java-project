/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.persistence;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.Objects;
import java.util.function.Supplier;
import org.example.billing.BillingRepository;
import org.example.billing.BillingView;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingLane;
import org.example.model.ParkingSpot;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.ParkingZone;
import org.example.model.Terminal;
import org.example.model.Vehicle;
import org.example.simulation.GateForecast;
import org.example.simulation.ScenarioSettings;
import org.example.simulation.ScenarioStore;
import org.example.simulation.SimulationRunner;

//Stores one airport layout and its mutable parking state in a MySQL database.
public final class MysqlAirportRepository {
    private static final int BATCH_SIZE = 500;

    private final String url;
    private final String user;
    private final String password;
    private final Supplier<SimulationRunner> runners;

    public MysqlAirportRepository(String url, String user, String password) {
        this(url, user, password, MysqlAirportRepository::simulatedRunner);
    }

    public MysqlAirportRepository(String url, String user, String password, Supplier<SimulationRunner> runners) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.runners = Objects.requireNonNull(runners);
    }

    public static MysqlAirportRepository fromEnvironment() {
        return fromEnvironment("jdbc:mysql://127.0.0.1:3306/mia_parking");
    }

    public static MysqlAirportRepository fromEnvironment(String defaultUrl) {
        String user = System.getenv("MIA_DB_USER");
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("Set MIA_DB_USER to the MySQL application user");
        }
        String url = System.getenv().getOrDefault("MIA_DB_URL", defaultUrl);
        return new MysqlAirportRepository(url, user, System.getenv().getOrDefault("MIA_DB_PASSWORD", ""));
    }

    public MysqlSimulationDataRepository simulationData() {
        return new MysqlSimulationDataRepository(this::openConnection);
    }

    public void initializeSimulationSchema() throws IOException, SQLException {
        try (Connection connection = openConnection()) {
            SimulationRunner.initializeSchema(connection);
        }
    }

    public void runSimulation(AirportConfiguration airport, int maxEvents) throws IOException, SQLException {
        try (Connection connection = openConnection()) {
            runners.get().run(connection, airport, maxEvents);
        }
    }

    private static SimulationRunner simulatedRunner() {
        return new SimulationRunner(new org.example.device.SimulatedEntryGate(),
                new org.example.device.SimulatedParkingSpotDevice(), new org.example.device.SimulatedExitGate());
    }

    public SimulationRunner.Playback openPlayback(AirportConfiguration airport) throws IOException, SQLException {
        return openPlayback(airport, false);
    }

    public SimulationRunner.Playback openPlayback(AirportConfiguration airport, boolean newRun)
            throws IOException, SQLException {
        Connection connection = openConnection();
        try {
            return runners.get().open(connection, airport, newRun);
        } catch (IOException | SQLException | RuntimeException error) {
            try {
                connection.close();
            } catch (SQLException closeError) {
                error.addSuppressed(closeError);
            }
            throw error;
        }
    }

    public SimulationView readSimulationView(String airportId, Long replayAt) throws SQLException {
        return readSimulationView(airportId, replayAt, null);
    }

    public SimulationView readSimulationView(String airportId, Long replayAt, Long replayRun) throws SQLException {
        try (Connection connection = openConnection()) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            SimulationView view = SimulationView.read(connection, airportId, replayAt, replayRun);
            connection.commit();
            return view;
        }
    }

    public ScenarioSettings readScenarioDraft(AirportConfiguration airport) throws IOException, SQLException {
        try (Connection connection = openConnection()) {
            return ScenarioStore.draft(connection, airport);
        }
    }

    public void saveScenarioDraft(AirportConfiguration airport, ScenarioSettings settings) throws IOException, SQLException {
        try (Connection connection = openConnection()) {
            ScenarioStore.saveDraft(connection, airport, settings);
        }
    }

    public List<Long> simulationRuns(String airportId) throws SQLException {
        try (Connection connection = openConnection()) {
            return ScenarioStore.runs(connection, airportId);
        }
    }

    public GateForecast.Snapshot readGateView(GateForecast forecast, int minutes)
            throws SQLException {
        try (Connection connection = openConnection()) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            var view = forecast.read(connection, minutes);
            connection.commit();
            return view;
        }
    }

    public BillingView readBillingView(String airportId, Long virtualAt, BillingView.Filter filter) throws SQLException {
        try (Connection connection = openConnection()) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            BillingView result = new BillingRepository().readView(connection, airportId, virtualAt, filter);
            connection.commit();
            return result;
        }
    }

    /** Loads the seed only once. The bootstrap row serializes concurrent startup imports. */
    public boolean initializeIfEmpty(SeedLoader seed) throws SQLException, IOException {
        try (Connection connection = openConnection()) {
            createSchema(connection);
            connection.setAutoCommit(false);
            try {
                boolean imported = !hasImportedLayout(connection);
                if (imported) {
                    insertAirport(connection, seed.load());
                    execute(connection, "UPDATE mia_bootstrap SET initialized = TRUE WHERE singleton_id = 1");
                }
                connection.commit();
                return imported;
            } catch (SQLException | IOException | RuntimeException error) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    error.addSuppressed(rollbackError);
                }
                throw error;
            }
        }
    }

    /** Reads a consistent snapshot for the dashboard or a simulation scenario. */
    public AirportConfiguration load() throws SQLException {
        try (Connection connection = openConnection()) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            AirportConfiguration airport = readAirport(connection);
            connection.commit();
            return airport;
        }
    }

    /** Updates the status only if it still has the value observed by the caller. */
    public boolean compareAndSetSpotStatus(String spotId, SpotStatus expected, SpotStatus next)
            throws SQLException {
        String sql = "UPDATE mia_parking_spot SET status = ? WHERE spot_id = ? AND status = ?";
        try (Connection connection = openConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, next.name());
            statement.setString(2, spotId);
            statement.setString(3, expected.name());
            return statement.executeUpdate() == 1;
        }
    }

    public Connection openConnection() throws SQLException {
        Properties settings = new Properties();
        settings.setProperty("user", user);
        settings.setProperty("password", password);
        settings.setProperty("connectTimeout", "5000");
        settings.setProperty("rewriteBatchedStatements", "true");
        return DriverManager.getConnection(url, settings);
    }

    private void createSchema(Connection connection) throws SQLException, IOException {
        try (InputStream input = MysqlAirportRepository.class.getResourceAsStream("/mysql-schema.sql")) {
            if (input == null) {
                throw new IOException("Missing mysql-schema.sql on the classpath");
            }
            String schema = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            for (String statement : schema.split(";")) {
                if (!statement.isBlank()) {
                    execute(connection, statement);
                }
            }
        }
        execute(connection, """
                INSERT INTO mia_bootstrap (singleton_id) VALUES (1)
                ON DUPLICATE KEY UPDATE singleton_id = 1
                """);
    }

    private boolean hasImportedLayout(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("""
                        SELECT initialized FROM mia_bootstrap WHERE singleton_id = 1 FOR UPDATE
                        """)) {
            if (!row.next()) {
                throw new SQLException("Airport bootstrap row is missing");
            }
            return row.getBoolean("initialized");
        }
    }

    private void insertAirport(Connection connection, AirportConfiguration airport) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO mia_airport (singleton_id, airport_id, name,
                    occupancy_warning_percent, allocation_stop_percent)
                VALUES (1, ?, ?, ?, ?)
                """)) {
            statement.setString(1, airport.airportId());
            statement.setString(2, airport.name());
            statement.setInt(3, airport.settings().occupancyWarningPercent());
            statement.setInt(4, airport.settings().allocationStopPercent());
            statement.executeUpdate();
        }

        batch(connection, "INSERT INTO mia_terminal (terminal_id, name) VALUES (?, ?)",
                airport.terminals().values(), (statement, terminal) -> {
                    statement.setString(1, terminal.terminalId());
                    statement.setString(2, terminal.name());
                });
        batch(connection, "INSERT INTO mia_parking_zone (zone_id, name) VALUES (?, ?)",
                airport.zones().values(), (statement, zone) -> {
                    statement.setString(1, zone.zoneId());
                    statement.setString(2, zone.name());
                });

        List<ZoneTerminal> links = airport.zones().values().stream()
                .flatMap(zone -> zone.terminalIds().stream().map(terminal -> new ZoneTerminal(zone.zoneId(), terminal)))
                .toList();
        batch(connection, "INSERT INTO mia_zone_terminal (zone_id, terminal_id) VALUES (?, ?)",
                links, (statement, link) -> {
                    statement.setString(1, link.zoneId());
                    statement.setString(2, link.terminalId());
                });
        batch(connection, "INSERT INTO mia_parking_lane (lane_id, zone_id) VALUES (?, ?)",
                airport.lanes().values(), (statement, lane) -> {
                    statement.setString(1, lane.laneId());
                    statement.setString(2, lane.zoneId());
                });

        Map<String, String> laneBySpot = new HashMap<>();
        airport.lanes().values().forEach(lane ->
                lane.spotIds().forEach(spotId -> laneBySpot.put(spotId, lane.laneId())));
        List<SpotInLane> spots = new ArrayList<>();
        for (ParkingZone zone : airport.zones().values()) {
            for (int index = 0; index < zone.spotIds().size(); index++) {
                String spotId = zone.spotIds().get(index);
                spots.add(new SpotInLane(airport.spots().get(spotId), laneBySpot.get(spotId), index));
            }
        }
        batch(connection, """
                INSERT INTO mia_parking_spot (spot_id, lane_id, position_in_zone, spot_type, vehicle_type,
                    is_accessible, charging_available, status, width_cm, length_cm, max_height_cm, x_cm, y_cm)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, spots, this::bindSpot);

        List<SpotDistance> distances = airport.walkingDistancesBySpot().entrySet().stream()
                .flatMap(spot -> spot.getValue().entrySet().stream()
                        .map(distance -> new SpotDistance(spot.getKey(), distance.getKey(), distance.getValue())))
                .toList();
        batch(connection, "INSERT INTO mia_spot_distance (spot_id, terminal_id, meters) VALUES (?, ?, ?)",
                distances, (statement, distance) -> {
                    statement.setString(1, distance.spotId());
                    statement.setString(2, distance.terminalId());
                    statement.setInt(3, distance.meters());
                });
    }

    private void bindSpot(PreparedStatement statement, SpotInLane entry) throws SQLException {
        ParkingSpot spot = entry.spot();
        statement.setString(1, spot.spotId());
        statement.setString(2, entry.laneId());
        statement.setInt(3, entry.positionInZone());
        statement.setString(4, spot.spotType().name());
        statement.setString(5, spot.vehicleType().name());
        statement.setBoolean(6, spot.accessible());
        statement.setBoolean(7, spot.chargingAvailable());
        statement.setString(8, spot.status().name());

        ParkingSpot.Dimensions dimensions = spot.dimensions();
        ParkingSpot.Position position = spot.position();
        setNullableInt(statement, 9, dimensions == null ? null : dimensions.widthCm());
        setNullableInt(statement, 10, dimensions == null ? null : dimensions.lengthCm());
        setNullableInt(statement, 11, dimensions == null ? null : dimensions.maxHeightCm());
        setNullableInt(statement, 12, position == null ? null : position.xCm());
        setNullableInt(statement, 13, position == null ? null : position.yCm());
    }

    private AirportConfiguration readAirport(Connection connection) throws SQLException {
        String airportId;
        String name;
        AirportConfiguration.Settings settings;
        try (Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT * FROM mia_airport WHERE singleton_id = 1")) {
            if (!row.next()) {
                throw new SQLException("The MySQL database has no initialized airport");
            }
            airportId = row.getString("airport_id");
            name = row.getString("name");
            settings = new AirportConfiguration.Settings(
                    row.getInt("occupancy_warning_percent"), row.getInt("allocation_stop_percent"));
        }

        Map<String, Terminal> terminals = new HashMap<>();
        readRows(connection, "SELECT terminal_id, name FROM mia_terminal", row -> {
            String id = row.getString("terminal_id");
            terminals.put(id, new Terminal(id, row.getString("name")));
        });

        Map<String, Set<String>> terminalIdsByZone = new HashMap<>();
        readRows(connection, "SELECT zone_id, terminal_id FROM mia_zone_terminal", row ->
                terminalIdsByZone.computeIfAbsent(row.getString("zone_id"), key -> new HashSet<>())
                        .add(row.getString("terminal_id")));

        Map<String, List<String>> spotIdsByZone = new HashMap<>();
        Map<String, List<String>> spotIdsByLane = new HashMap<>();
        Map<String, ParkingSpot> spots = new HashMap<>();
        readRows(connection, """
                SELECT s.spot_id, s.lane_id, s.spot_type, s.vehicle_type, s.is_accessible,
                       s.charging_available, s.status, s.width_cm, s.length_cm, s.max_height_cm,
                       s.x_cm, s.y_cm, l.zone_id
                FROM mia_parking_spot s JOIN mia_parking_lane l ON l.lane_id = s.lane_id
                ORDER BY l.zone_id, s.position_in_zone
                """, row -> {
                    ParkingSpot spot = readSpot(row);
                    spots.put(spot.spotId(), spot);
                    spotIdsByLane.computeIfAbsent(row.getString("lane_id"), key -> new ArrayList<>())
                            .add(spot.spotId());
                    spotIdsByZone.computeIfAbsent(row.getString("zone_id"), key -> new ArrayList<>())
                            .add(spot.spotId());
                });

        Map<String, ParkingLane> lanes = new HashMap<>();
        readRows(connection, "SELECT lane_id, zone_id FROM mia_parking_lane", row -> {
            String id = row.getString("lane_id");
            lanes.put(id, new ParkingLane(id, row.getString("zone_id"),
                    spotIdsByLane.getOrDefault(id, List.of())));
        });

        Map<String, ParkingZone> zones = new HashMap<>();
        readRows(connection, "SELECT zone_id, name FROM mia_parking_zone", row -> {
            String id = row.getString("zone_id");
            zones.put(id, new ParkingZone(id, row.getString("name"),
                    spotIdsByZone.getOrDefault(id, List.of()), terminalIdsByZone.getOrDefault(id, Set.of())));
        });

        Map<String, Map<String, Integer>> distances = new HashMap<>();
        readRows(connection, "SELECT spot_id, terminal_id, meters FROM mia_spot_distance", row ->
                distances.computeIfAbsent(row.getString("spot_id"), key -> new HashMap<>())
                        .put(row.getString("terminal_id"), row.getInt("meters")));

        return new AirportConfiguration(airportId, name, settings, terminals, zones, lanes, spots, distances);
    }

    private ParkingSpot readSpot(ResultSet row) throws SQLException {
        Integer width = row.getObject("width_cm", Integer.class);
        Integer x = row.getObject("x_cm", Integer.class);
        Integer y = row.getObject("y_cm", Integer.class);
        ParkingSpot.Dimensions dimensions = width == null ? null
                : new ParkingSpot.Dimensions(width, row.getInt("length_cm"), row.getInt("max_height_cm"));
        ParkingSpot.Position position = x == null || y == null ? null : new ParkingSpot.Position(x, y);
        return new ParkingSpot(
                row.getString("spot_id"),
                ParkingSpot.SpotType.valueOf(row.getString("spot_type")),
                Vehicle.VehicleType.valueOf(row.getString("vehicle_type")),
                row.getBoolean("is_accessible"), row.getBoolean("charging_available"),
                SpotStatus.valueOf(row.getString("status")), dimensions, position);
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void readRows(Connection connection, String sql, RowReader reader) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                reader.read(rows);
            }
        }
    }

    private static <T> void batch(Connection connection, String sql, Iterable<T> rows, RowBinder<T> binder)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int pending = 0;
            for (T row : rows) {
                binder.bind(statement, row);
                statement.addBatch();
                if (++pending == BATCH_SIZE) {
                    statement.executeBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                statement.executeBatch();
            }
        }
    }

    private static void setNullableInt(PreparedStatement statement, int index, Integer value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }

    @FunctionalInterface
    public interface SeedLoader {
        AirportConfiguration load() throws IOException;
    }

    @FunctionalInterface
    private interface RowReader {
        void read(ResultSet row) throws SQLException;
    }

    @FunctionalInterface
    private interface RowBinder<T> {
        void bind(PreparedStatement statement, T row) throws SQLException;
    }

    private record ZoneTerminal(String zoneId, String terminalId) {
    }

    private record SpotInLane(ParkingSpot spot, String laneId, int positionInZone) {
    }

    private record SpotDistance(String spotId, String terminalId, int meters) {
    }
}
