/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import org.example.model.AllocationRequest;
import org.example.model.AllocationRequest.Driver;
import org.example.model.AllocationRequest.FlightChoice;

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

    Generated generate(Connection connection, long runId, long seed, long number, long virtualAt, String bookedPlate)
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

    static EntryGate.Reading plannedReading(long number, AllocationRequest planned) {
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

    Driver driver(String plate) throws SQLException {
        var driver = byPlate.get(plate);
        if (driver == null) throw new SQLException("Vehicle is missing from run snapshot: " + plate);
        return driver;
    }

    static Generated restore(Driver driver, FlightChoice flight, long virtualAt, boolean electric,
            boolean charging, boolean accessible, long duration, long delay, long parkDelay) {
        boolean valid = driver.identityActive() && driver.subscriptionActive()
                && driver.validFrom() <= virtualAt && virtualAt < driver.validUntil();
        return new Generated(new AllocationRequest(driver, dimensions(driver.vehicleType(), driver.plate().hashCode()), flight, valid,
                electric, charging, accessible, duration), delay, parkDelay);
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

    record Generated(AllocationRequest request, long nextArrivalDelay, long parkDelay) { }
}
