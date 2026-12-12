/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.example.model.AirportConfiguration;
import java.util.SplittableRandom;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.EntryRequest;
import org.example.model.Vehicle;
import org.example.device.EntryGate;
import java.time.Duration;
import java.util.Locale;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;

public final class ArrivalSimulator {
    private static final int CAR_EV_PERCENT = 20;
    private static final int COMMERCIAL_EV_PERCENT = 10;
    private static final int EV_CHARGING_REQUEST_PERCENT = 35;
    private static final int ACCESSIBLE_REQUEST_PERCENT = 2;

    private final List<Driver> drivers;
    private final Map<String, Driver> byPlate;
    private final AirportConfiguration airport;
    private final ScenarioSettings settings;

    ArrivalSimulator(Connection connection, long runId, AirportConfiguration airport, ScenarioSettings settings)
            throws SQLException {
        this.airport = airport;
        this.settings = settings;
        String sql = """
                SELECT user_id, identity_ref, category, identity_active, license_plate, vehicle_type,
                       subscription_number, valid_from_utc, valid_until_utc, subscription_active
                FROM parking_simulation.sim_driver WHERE run_id = ? ORDER BY license_plate
                """;
        List<Driver> pool = new ArrayList<>();
        try (var query = connection.prepareStatement(sql)) {
            query.setLong(1, runId);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    pool.add(new Driver(rows.getString("user_id"), rows.getString("identity_ref"),
                            UserType.valueOf(rows.getString("category")), rows.getBoolean("identity_active"),
                            rows.getString("license_plate"), VehicleType.valueOf(rows.getString("vehicle_type")),
                            rows.getString("subscription_number"),
                            utcSeconds(rows.getObject("valid_from_utc", LocalDateTime.class)),
                            utcSeconds(rows.getObject("valid_until_utc", LocalDateTime.class)),
                            rows.getBoolean("subscription_active")));
                }
            }
        }
        if (pool.isEmpty()) {
            throw new SQLException("Seed parking_users before running the simulation");
        }
        drivers = List.copyOf(pool);
        byPlate = drivers.stream().collect(Collectors.toUnmodifiableMap(Driver::plate, Function.identity()));
    }

    Request generate(Connection connection, long runId, long seed, long number, long virtualAt, String bookedPlate)
            throws SQLException {
        var random = new SplittableRandom(seed + number * 0x9E3779B97F4A7C15L);
        Driver driver = bookedPlate == null ? drivers.get(random.nextInt(drivers.size())) : driver(bookedPlate);
        var terminals = airport.zones().get(settings.zone(airport, random)).terminalIds();
        FlightChoice flight = chooseFlight(connection, runId, virtualAt, random, terminals);
        int vehicleHash = driver.plate().hashCode();
        int evPercent = switch (driver.vehicleType()) {
            case CAR -> CAR_EV_PERCENT;
            case COMMERCIAL -> COMMERCIAL_EV_PERCENT;
            case MOTORCYCLE -> 0;
        };
        boolean electric = Math.floorMod(new SplittableRandom(vehicleHash).nextInt(), 100) < evPercent;
        boolean charging = bookedPlate == null && electric && random.nextInt(100) < EV_CHARGING_REQUEST_PERCENT;
        boolean accessible = bookedPlate == null && random.nextInt(100) < ACCESSIBLE_REQUEST_PERCENT;
        long duration = settings.duration(random, driver.category() == UserType.PROFESSIONAL_TRANSPORT_OPERATOR);
        return restore(driver, flight, virtualAt, electric, charging, accessible, duration,
                random.nextLong(settings.minArrival(), settings.maxArrival() + 1L), random.nextLong(45, 151));
    }

    static EntryGate.Reading plannedReading(long number, Request planned) {
        var flight = planned.flight();
        int mode = number < 0 ? 1 : Math.floorMod(number, 4);
        boolean flightInput = mode == 1 || mode == 3;
        var input = new EntryRequest(new Vehicle(planned.driver().plate(), planned.driver().vehicleType()),
                flightInput && flight.departure() ? flight.number() : null,
                flightInput && !flight.departure() ? flight.number() : null,
                mode == 0 ? flight.terminalId() : null, mode == 2 ? flight.airline() : null,
                planned.driver().subscriptionNumber(), Duration.ofSeconds(planned.expectedSeconds()),
                planned.charging(), planned.accessible());
        return new EntryGate.Reading(Math.floorMod(number, 2) == 0 ? "G2" : "G1", input,
                planned.size(), planned.electric());
    }

    Request resolve(Connection connection, long runId, long at, EntryGate.Reading reading, Request planned)
            throws SQLException {
        EntryRequest input = reading.request();
        Driver driver = byPlate.get(input.vehicle().licensePlate());
        if (driver == null) throw new IllegalArgumentException("UNKNOWN_PLATE");
        var flight = destination(connection, runId, at, input, planned.flight());
        boolean valid = driver.identityActive() && driver.subscriptionActive()
                && driver.validFrom() <= at && at < driver.validUntil()
                && (input.subscriptionNumber() == null || input.subscriptionNumber().equals(driver.subscriptionNumber()));
        long duration = input.expectedStay() == null ? 3600 : Math.max(1, input.expectedStay().getSeconds());
        return new Request(driver, reading.dimensions(), flight, valid, reading.electric(), input.chargingRequired(),
                input.accessibleSpotRequired(), duration, planned.nextArrivalDelay(), planned.parkDelay());
    }

    private FlightChoice destination(Connection connection, long runId, long at, EntryRequest input,
            FlightChoice planned) throws SQLException {
        if (present(input.departureFlightNumber())) {
            return findDestination(connection, runId, at, input.departureFlightNumber(), "DEPARTURE");
        }
        if (present(input.arrivalFlightNumber())) {
            return findDestination(connection, runId, at, input.arrivalFlightNumber(), "ARRIVAL");
        }
        if (present(input.terminalId())) {
            String terminal = input.terminalId().strip().toUpperCase(Locale.ROOT);
            if (!airport.terminals().containsKey(terminal)) throw new IllegalArgumentException("UNKNOWN_TERMINAL");
            // Retain the plan's flight reference for older schemas. The recorded gate input has no flight.
            return new FlightChoice(planned.id(), terminal, false, at, null, null, null);
        }
        return findDestination(connection, runId, at, input.airlineCode(), null);
    }

    private static FlightChoice findDestination(Connection connection, long runId, long at, String value,
            String direction) throws SQLException {
        String sql = direction == null ? """
                SELECT * FROM parking_simulation.sim_flight
                WHERE run_id=? AND airline_code=? AND scheduled_at>=?
                ORDER BY scheduled_at,flight_id LIMIT 1
                """ : """
                SELECT * FROM parking_simulation.sim_flight
                WHERE run_id=? AND flight_number=? AND direction=?
                ORDER BY ABS(scheduled_at-?),scheduled_at,flight_id LIMIT 1
                """;
        try (var query = connection.prepareStatement(sql)) {
            query.setLong(1, runId);
            query.setString(2, value.strip().toUpperCase(Locale.ROOT));
            if (direction != null) query.setString(3, direction);
            query.setLong(direction == null ? 3 : 4, at);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalArgumentException(direction == null ? "NO_AIRLINE_FLIGHT" : "UNKNOWN_FLIGHT");
                return new FlightChoice(rows.getLong("flight_id"), rows.getString("terminal_id"),
                        direction != null && direction.equals("DEPARTURE"), rows.getLong("scheduled_at"),
                        direction == null ? null : rows.getString("flight_number"), rows.getString("airline_code"),
                        direction == null ? null : rows.getString("remote_airport_code"));
            }
        }
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    Driver driver(String plate) throws SQLException {
        var driver = byPlate.get(plate);
        if (driver == null) throw new SQLException("Vehicle is missing from run snapshot: " + plate);
        return driver;
    }

    static Request restore(Driver driver, FlightChoice flight, long virtualAt, boolean electric,
            boolean charging, boolean accessible, long duration, long delay, long parkDelay) {
        boolean valid = driver.identityActive() && driver.subscriptionActive()
                && driver.validFrom() <= virtualAt && virtualAt < driver.validUntil();
        return new Request(driver, dimensions(driver.vehicleType(), driver.plate().hashCode()), flight, valid,
                electric, charging, accessible, duration, delay, parkDelay);
    }

    private static FlightChoice chooseFlight(Connection connection, long runId, long at, SplittableRandom random,
            java.util.Set<String> terminals) throws SQLException {
        String sql = """
                SELECT flight_id, terminal_id, direction, scheduled_at, flight_number, airline_code, remote_airport_code
                FROM parking_simulation.sim_flight WHERE run_id = ? AND scheduled_at >= ?
                ORDER BY scheduled_at, flight_id LIMIT 80
                """;
        List<FlightChoice> choices = new ArrayList<>();
        try (var query = connection.prepareStatement(sql)) {
            query.setLong(1, runId);
            query.setLong(2, at);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    choices.add(new FlightChoice(rows.getLong(1), rows.getString(2),
                            "DEPARTURE".equals(rows.getString(3)), rows.getLong(4), rows.getString(5),
                            rows.getString(6), rows.getString(7)));
                }
            }
        }
        if (choices.isEmpty()) {
            throw new SQLException("No cached flight is available at the virtual arrival time");
        }
        var preferred = choices.stream().filter(flight -> terminals.contains(flight.terminalId())).toList();
        var candidates = preferred.isEmpty() ? choices : preferred;
        return candidates.get(random.nextInt(candidates.size()));
    }

    private static Dimensions dimensions(VehicleType type, int plateHash) {
        int variation = Math.floorMod(plateHash, 25);
        return switch (type) {
            case CAR -> new Dimensions(170 + variation, 395 + variation * 3, 145 + variation);
            case MOTORCYCLE -> new Dimensions(70 + variation, 185 + variation, 105 + variation);
            case COMMERCIAL -> new Dimensions(200 + variation, 515 + variation * 5, 240 + variation * 2);
        };
    }

    private static long utcSeconds(LocalDateTime time) {
        return time == null ? Long.MIN_VALUE : time.toEpochSecond(ZoneOffset.UTC);
    }

    record Driver(String id, String identityRef, UserType category, boolean identityActive, String plate,
            VehicleType vehicleType, String subscriptionNumber, long validFrom, long validUntil,
            boolean subscriptionActive) {
    }

    record FlightChoice(long id, String terminalId, boolean departure, long scheduledAt, String number,
            String airline, String remoteAirport) {
    }

    public record Request(Driver driver, Dimensions size, FlightChoice flight, boolean subscriptionValid, boolean electric,
            boolean charging, boolean accessible, long expectedSeconds, long nextArrivalDelay, long parkDelay) {
        private static final Dimensions STANDARD_CAR_LIMIT = new Dimensions(260, 530, 230);

        public VehicleType vehicleType() {
            if (driver.vehicleType() == VehicleType.MOTORCYCLE) {
                return VehicleType.MOTORCYCLE;
            }
            if (size.widthCm() > STANDARD_CAR_LIMIT.widthCm()
                    || size.lengthCm() > STANDARD_CAR_LIMIT.lengthCm()
                    || size.maxHeightCm() > STANDARD_CAR_LIMIT.maxHeightCm()) {
                return VehicleType.COMMERCIAL;
            }
            return VehicleType.CAR;
        }
    }
}
