/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Properties;
import org.example.config.AirportLayoutGenerator;
import org.example.config.AirportXmlLoader;
import org.example.model.AirportConfiguration;
import org.example.persistence.MysqlAirportRepository;
import org.example.ui.AirportDashboard;

public class Main {
    private static final String PROFILE_RESOURCE = "/airports.properties";

    public static void main(String[] args) {
        if (args.length > 1) {
            System.err.println("Usage: Main [--simulate[=max-events] | path-to-seed-airport-xml]");
            System.exit(1);
        }

        try {
            String option = args.length == 0 ? "" : args[0];
            int simulationEvents = simulationEvents(option);
            if (args.length == 1 && simulationEvents == 0) {
                start(MysqlAirportRepository.fromEnvironment(),
                        () -> loadSeed(Files.newInputStream(Path.of(args[0])), args[0], null), null, 0);
            } else {
                AirportProfile profile = readActiveProfile();
                start(MysqlAirportRepository.fromEnvironment(profile.jdbcUrl()),
                        () -> loadSeed(Main.class.getResourceAsStream(profile.xml()), profile.xml(), profile.id()),
                        profile.id(), simulationEvents);
            }
        } catch (IOException | SQLException | IllegalArgumentException e) {
            System.err.println("Could not start parking system: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void start(MysqlAirportRepository repository, MysqlAirportRepository.SeedLoader seed,
            String expectedId, int simulationEvents) throws IOException, SQLException {
        boolean initialized = repository.initializeIfEmpty(seed);
        AirportConfiguration airport = repository.load();
        checkAirportId(expectedId, airport.airportId(), "MySQL database");
        if (initialized) {
            System.out.println("Generated the airport layout from its overview and saved it to MySQL.");
        }
        System.out.printf("Loaded %s (%s) from MySQL: %d terminals, %d zones, %d lanes, %d parking spots.%n",
                airport.name(), airport.airportId(), airport.terminals().size(),
                airport.zones().size(), airport.lanes().size(), airport.spots().size());
        if (simulationEvents > 0) {
            repository.runSimulation(airport, simulationEvents);
        } else if (!GraphicsEnvironment.isHeadless()) {
            repository.initializeSimulationSchema();
            AirportDashboard.open(airport, repository);
        }
    }

    private static int simulationEvents(String option) {
        if (option.equals("--simulate")) {
            return 200;
        }
        if (!option.startsWith("--simulate=")) {
            return 0;
        }
        int maxEvents = Integer.parseInt(option.substring("--simulate=".length()));
        if (maxEvents < 1) {
            throw new IllegalArgumentException("Simulation event limit must be positive");
        }
        return maxEvents;
    }

    private static AirportProfile readActiveProfile() throws IOException {
        Properties settings = new Properties();
        try (InputStream input = Main.class.getResourceAsStream(PROFILE_RESOURCE)) {
            if (input == null) {
                throw new IOException("Missing " + PROFILE_RESOURCE + " on the classpath");
            }
            settings.load(input);
        }
        String id = requiredProperty(settings, "activeAirport");
        String xml = requiredProperty(settings, id + ".xml");
        return new AirportProfile(id, xml.startsWith("/") ? xml : "/" + xml,
                requiredProperty(settings, id + ".jdbcUrl"));
    }

    private static String requiredProperty(Properties settings, String key) throws IOException {
        String value = settings.getProperty(key, "").strip();
        if (value.isEmpty()) {
            throw new IOException("Missing " + key + " in " + PROFILE_RESOURCE);
        }
        return value;
    }

    private static AirportConfiguration loadSeed(InputStream input, String source, String expectedId)
            throws IOException {
        try (input) {
            if (input == null) {
                throw new IOException("Missing airport overview " + source);
            }
            var overview = new AirportXmlLoader().load(input);
            checkAirportId(expectedId, overview.airportId(), source);
            return new AirportLayoutGenerator().generate(overview);
        }
    }

    private static void checkAirportId(String expected, String actual, String source) throws IOException {
        if (expected != null && !expected.equals(actual)) {
            throw new IOException(source + " contains airport " + actual + ", but activeAirport selects " + expected);
        }
    }

    private record AirportProfile(String id, String xml, String jdbcUrl) {
    }
}
