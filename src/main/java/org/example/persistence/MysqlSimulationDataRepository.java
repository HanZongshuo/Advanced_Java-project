/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.example.model.AirportConfiguration;
import org.example.model.Flight;
import org.example.model.User;
import org.example.model.Vehicle;

//Queries the shared user and flight data on the airport's MySQL server.
public final class MysqlSimulationDataRepository {
    private final ConnectionFactory connections;

    MysqlSimulationDataRepository(ConnectionFactory connections) {
        this.connections = connections;
    }

    /** Matches an active simulated identity to a registered license plate. */
    public Optional<User> verifyIdentity(String identityRef, String licensePlate) throws SQLException {
        String sql = """
                SELECT u.user_id, u.category, s.subscription_number
                FROM parking_users.user_profile u
                JOIN parking_users.registered_vehicle v ON v.user_id = u.user_id
                LEFT JOIN parking_users.subscription s ON s.user_id = u.user_id
                WHERE u.identity_ref = ? AND v.license_plate = ? AND u.active = TRUE
                """;
        try (Connection connection = connections.open();
                PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, identityRef);
            query.setString(2, normalizedCode(licensePlate));
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.of(new User(rows.getString("user_id"),
                        User.UserType.valueOf(rows.getString("category")), rows.getString("subscription_number")));
            }
        }
    }

    public Optional<Vehicle> findVehicle(String licensePlate) throws SQLException {
        String sql = """
                SELECT license_plate, vehicle_type FROM parking_users.registered_vehicle WHERE license_plate = ?
                """;
        try (Connection connection = connections.open();
                PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, normalizedCode(licensePlate));
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Vehicle(rows.getString("license_plate"),
                        Vehicle.VehicleType.valueOf(rows.getString("vehicle_type"))));
            }
        }
    }

    /** Checks ownership and subscription validity at the supplied simulation time. */
    public boolean hasValidSubscription(String subscriptionNumber, String licensePlate, Instant at)
            throws SQLException {
        String sql = """
                SELECT 1
                FROM parking_users.subscription s
                JOIN parking_users.user_profile u ON u.user_id = s.user_id
                JOIN parking_users.registered_vehicle v ON v.user_id = u.user_id
                WHERE s.subscription_number = ? AND v.license_plate = ?
                    AND u.active = TRUE AND s.active = TRUE
                    AND s.valid_from_utc <= ? AND s.valid_until_utc > ?
                """;
        LocalDateTime time = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        try (Connection connection = connections.open();
                PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, subscriptionNumber);
            query.setString(2, normalizedCode(licensePlate));
            query.setObject(3, time);
            query.setObject(4, time);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    /** Uses the airport layout stored in the database selected by this repository. */
    public List<Flight> findFlights(String airportId, String flightNumber, Flight.Direction direction,
            Instant fromInclusive, Instant toExclusive) throws SQLException {
        String sql = """
                SELECT t.terminal_id FROM mia_airport a
                CROSS JOIN mia_terminal t
                WHERE a.airport_id = ?
                ORDER BY t.terminal_id
                """;
        try (Connection connection = connections.open();
                PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, airportId);
            List<String> terminals = new ArrayList<>();
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    terminals.add(rows.getString("terminal_id"));
                }
            }
            return findFlights(connection, airportId, terminals, flightNumber, direction, fromInclusive, toExclusive);
        }
    }

    /** Projects the shared schedule onto the supplied layout, including newly generated airports. */
    public List<Flight> findFlights(AirportConfiguration airport, String flightNumber, Flight.Direction direction,
            Instant fromInclusive, Instant toExclusive) throws SQLException {
        List<String> terminals = airport.terminals().keySet().stream().sorted().toList();
        try (Connection connection = connections.open()) {
            return findFlights(connection, airport.airportId(), terminals, flightNumber, direction,
                    fromInclusive, toExclusive);
        }
    }

    private List<Flight> findFlights(Connection connection, String airportId, List<String> terminals,
            String flightNumber, Flight.Direction direction, Instant fromInclusive, Instant toExclusive)
            throws SQLException {
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("The flight lookup interval must have a positive duration");
        }
        if (terminals.isEmpty()) {
            return List.of();
        }
        String sql = """
                SELECT f.flight_number, f.airline_code, a.name, f.terminal_slot,
                       f.remote_airport_code, f.scheduled_at_utc
                FROM parking_flights.flight_template f
                JOIN parking_flights.airline a ON a.airline_code = f.airline_code
                WHERE f.flight_number = ? AND f.direction = ?
                    AND f.scheduled_at_utc >= ? AND f.scheduled_at_utc < ?
                    AND f.remote_airport_code <> ?
                ORDER BY f.scheduled_at_utc
                """;
        List<Flight> flights = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, normalizedCode(flightNumber));
            query.setString(2, direction.name());
            query.setObject(3, LocalDateTime.ofInstant(fromInclusive, ZoneOffset.UTC));
            query.setObject(4, LocalDateTime.ofInstant(toExclusive, ZoneOffset.UTC));
            query.setString(5, airportId);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    String terminal = terminals.get((int) (rows.getLong("terminal_slot") % terminals.size()));
                    String remote = rows.getString("remote_airport_code");
                    boolean arrival = direction == Flight.Direction.ARRIVAL;
                    flights.add(new Flight(airportId, rows.getString("flight_number"), rows.getString("airline_code"),
                            rows.getString("name"), terminal, arrival ? remote : airportId,
                            arrival ? airportId : remote, direction,
                            rows.getObject("scheduled_at_utc", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
                }
            }
        }
        return List.copyOf(flights);
    }

    private static String normalizedCode(String code) {
        return code == null ? null : code.strip().toUpperCase(Locale.ROOT);
    }

    @FunctionalInterface
    interface ConnectionFactory {
        Connection open() throws SQLException;
    }
}
