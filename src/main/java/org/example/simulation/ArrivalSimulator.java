
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import org.example.config.SimulationConfig;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingZone;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;

final class ArrivalSimulator {

    private static final int CAR_EV_PERCENT = 20;
    private static final int COMMERCIAL_EV_PERCENT = 10;
    private static final int EV_CHARGING_REQUEST_PERCENT = 35;
    private static final int ACCESSIBLE_REQUEST_PERCENT = 2;
    //private static final int DAY_SECONDS = 86_400;

    private final List<Driver> drivers;
    private final AirportConfiguration airport;

    ArrivalSimulator(Connection connection,
                     long runId,
                     AirportConfiguration airport)
            throws SQLException {

        this.airport = airport;

        String sql = """
                SELECT user_id, identity_ref, category,
                       identity_active, license_plate,
                       vehicle_type, subscription_number,
                       valid_from_utc, valid_until_utc,
                       subscription_active
                FROM parking_simulation.sim_driver
                WHERE run_id = ?
                ORDER BY license_plate
                """;

        List<Driver> pool = new ArrayList<>();

        try (var query = connection.prepareStatement(sql)) {

            query.setLong(1, runId);

            try (var rows = query.executeQuery()) {

                while (rows.next()) {

                    pool.add(new Driver(
                            rows.getString("user_id"),
                            rows.getString("identity_ref"),
                            UserType.valueOf(
                                    rows.getString("category")),
                            rows.getBoolean("identity_active"),
                            rows.getString("license_plate"),
                            VehicleType.valueOf(
                                    rows.getString("vehicle_type")),
                            rows.getString("subscription_number"),
                            utcSeconds(rows.getObject(
                                    "valid_from_utc",
                                    LocalDateTime.class)),
                            utcSeconds(rows.getObject(
                                    "valid_until_utc",
                                    LocalDateTime.class)),
                            rows.getBoolean("subscription_active")
                    ));
                }
            }
        }

        if (pool.isEmpty()) {
            throw new SQLException(
                    "Seed parking_users before running the simulation");
        }

        drivers = List.copyOf(pool);
    }

    Request generate(Connection connection, long runId, long seed, long number, long virtualAt) throws SQLException {
        var random = new SplittableRandom(seed + number * 0x9E3779B97F4A7C15L);
        Driver driver = drivers.get(random.nextInt(drivers.size()));
        // Select the preferred parking zone
        ParkingZone preferredZone = chooseZone(random);
        System.out.println("User " + number + " preferred zone: " + preferredZone.zoneId());
        // Select a flight associated with this zone
        FlightChoice flight = chooseFlight(connection, runId, virtualAt, random, preferredZone);
        boolean subscriptionValid = driver.identityActive() && driver.subscriptionActive() && driver.validFrom() <= virtualAt && virtualAt < driver.validUntil();
        int vehicleHash = driver.plate().hashCode();
        int evPercent = switch (driver.vehicleType()) {
            case CAR -> CAR_EV_PERCENT;
            case COMMERCIAL -> COMMERCIAL_EV_PERCENT;
            case MOTORCYCLE -> 0;
        };

        boolean electric = Math.floorMod(new SplittableRandom(vehicleHash).nextInt(), 100) < evPercent;
        boolean charging = electric && random.nextInt(100) < EV_CHARGING_REQUEST_PERCENT;
        boolean accessible =random.nextInt(100) < ACCESSIBLE_REQUEST_PERCENT;
        long duration = SimulationConfig.generateParkingDuration(
                random,
                driver.category()
                        == UserType.PROFESSIONAL_TRANSPORT_OPERATOR
        );

        return new Request(
                driver,
                dimensions(driver.vehicleType(), vehicleHash),
                flight,
                subscriptionValid,
                electric,
                charging,
                accessible,
                duration,
                random.nextLong(
                        SimulationConfig.ARRIVAL_MIN_SECONDS,
                        SimulationConfig.ARRIVAL_MAX_SECONDS + 1),
                SimulationConfig.generateEntryTravelTime(random),
                preferredZone.zoneId()
        );
    }

    private ParkingZone chooseZone(SplittableRandom random) {

        List<ParkingZone> zones =
                new ArrayList<>(airport.zones().values());

        double totalWeight = 0;

        for (ParkingZone zone : zones) {
            totalWeight += SimulationConfig.getZoneWeight(
                    airport.airportId(),
                    zone.zoneId());
        }

        if (!Double.isFinite(totalWeight)
                || totalWeight <= 0) {
            throw new IllegalStateException(
                    "Total zone weight must be positive and finite");
        }

        double value = random.nextDouble(totalWeight);

        ParkingZone lastPositive = null;

        for (ParkingZone zone : zones) {

            double weight = SimulationConfig.getZoneWeight(
                    airport.airportId(),
                    zone.zoneId());

            if (weight <= 0) {
                continue;
            }

            lastPositive = zone;

            if (value < weight) {
                return zone;
            }

            value -= weight;
        }

        return lastPositive;
    }

    private static FlightChoice chooseFlight(
            Connection connection,
            long runId,
            long at,
            SplittableRandom random,
            ParkingZone preferredZone)
            throws SQLException {

        String sql = """
                SELECT flight_id, terminal_id,
                       direction, scheduled_at
                FROM parking_simulation.sim_flight
                WHERE run_id = ?
                AND scheduled_at >= ?
                ORDER BY scheduled_at, flight_id
                LIMIT 80
                """;

        List<FlightChoice> choices = new ArrayList<>();
        List<FlightChoice> preferredChoices = new ArrayList<>();

        try (var query = connection.prepareStatement(sql)) {

            query.setLong(1, runId);
            query.setLong(2, at);

            try (var rows = query.executeQuery()) {

                while (rows.next()) {

                    FlightChoice flight = new FlightChoice(
                            rows.getLong(1),
                            rows.getString(2),
                            "DEPARTURE".equals(rows.getString(3)),
                            rows.getLong(4)
                    );

                    choices.add(flight);

                    if (preferredZone.terminalIds()
                            .contains(flight.terminalId())) {

                        preferredChoices.add(flight);
                    }
                }
            }
        }

        if (choices.isEmpty()) {
            throw new SQLException(
                    "No cached flight is available at the virtual arrival time");
        }

        if (!preferredChoices.isEmpty()) {
            return preferredChoices.get(
                    random.nextInt(preferredChoices.size()));
        }

        // Fall back to the original flight selection
        return choices.get(random.nextInt(choices.size()));
    }

    private static Dimensions dimensions(
            VehicleType type, int plateHash) {

        int variation = Math.floorMod(plateHash, 25);

        return switch (type) {

            case CAR -> new Dimensions(
                    170 + variation,
                    395 + variation * 3,
                    145 + variation);

            case MOTORCYCLE -> new Dimensions(
                    70 + variation,
                    185 + variation,
                    105 + variation);

            case COMMERCIAL -> new Dimensions(
                    200 + variation,
                    515 + variation * 5,
                    240 + variation * 2);
        };
    }

    private static long utcSeconds(LocalDateTime time) {

        return time == null
                ? Long.MIN_VALUE
                : time.toEpochSecond(ZoneOffset.UTC);
    }

    record Driver(
            String id,
            String identityRef,
            UserType category,
            boolean identityActive,
            String plate,
            VehicleType vehicleType,
            String subscriptionNumber,
            long validFrom,
            long validUntil,
            boolean subscriptionActive) {
    }

    record FlightChoice(
            long id,
            String terminalId,
            boolean departure,
            long scheduledAt) {
    }

    record Request(
            Driver driver,
            Dimensions size,
            FlightChoice flight,
            boolean subscriptionValid,
            boolean electric,
            boolean charging,
            boolean accessible,
            long expectedSeconds,
            long nextArrivalDelay,
            long parkDelay,
            String preferredZoneId) {
    }
}
