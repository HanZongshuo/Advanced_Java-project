
package org.example.config;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Properties;
import java.util.SplittableRandom;

import org.example.simulation.AnomalyType;

public final class SimulationConfig {

    private static volatile Properties PROPERTIES = new Properties();

    public static volatile long ARRIVAL_MIN_SECONDS;
    public static volatile long ARRIVAL_MAX_SECONDS;

    private static volatile DurationBand[] DURATION_BANDS;

    private static volatile long TRANSPORT_MIN_MINUTES;
    private static volatile long TRANSPORT_MAX_MINUTES;

    public static volatile int MAX_CONCURRENT_USERS;
    public static volatile int WRONG_PARKING_PERCENT;

    public static volatile int ENTRY_DELAY_PERCENT;
    public static volatile long ENTRY_NORMAL_MIN_SECONDS;
    public static volatile long ENTRY_NORMAL_MAX_SECONDS;
    public static volatile long ENTRY_DELAY_MIN_SECONDS;
    public static volatile long ENTRY_DELAY_MAX_SECONDS;

    public static volatile int EXIT_DELAY_PERCENT;
    public static volatile long EXIT_NORMAL_MIN_SECONDS;
    public static volatile long EXIT_NORMAL_MAX_SECONDS;
    public static volatile long EXIT_DELAY_MIN_SECONDS;
    public static volatile long EXIT_DELAY_MAX_SECONDS;

    public static volatile int OVERSTAY_PERCENT;
    public static volatile long OVERSTAY_MIN_MINUTES;
    public static volatile long OVERSTAY_MAX_MINUTES;

    public static volatile boolean ANOMALY_ENABLED;

    static {
        try (InputStream input =
                     SimulationConfig.class.getResourceAsStream(
                             "/simulation.properties")) {

            if (input != null) {
                PROPERTIES.load(input);
            }

        } catch (IOException e) {
            throw new IllegalStateException(
                    "Cannot load simulation configuration", e);
        }

        // 1. Arrival frequency
        ARRIVAL_MIN_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "arrival.minSeconds", "6"));

        ARRIVAL_MAX_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "arrival.maxSeconds", "24"));

        if (ARRIVAL_MIN_SECONDS <= 0
                || ARRIVAL_MAX_SECONDS < ARRIVAL_MIN_SECONDS
                || ARRIVAL_MAX_SECONDS == Long.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "Invalid arrival interval");
        }

        // 3. Parking duration distribution
        DURATION_BANDS = new DurationBand[]{
                loadBand("short", 85, 30, 1439),
                loadBand("medium", 10, 1440, 4320),
                loadBand("long", 4, 4321, 10080),
                loadBand("extended", 1, 10081, 43200)
        };

        double totalWeight = 0;

        for (DurationBand band : DURATION_BANDS) {
            totalWeight += band.weight();
        }

        if (!Double.isFinite(totalWeight)
                || totalWeight <= 0) {
            throw new IllegalArgumentException(
                    "Invalid total duration weight");
        }

        TRANSPORT_MIN_MINUTES = Long.parseLong(
                PROPERTIES.getProperty(
                        "duration.transport.minMinutes", "30"));

        TRANSPORT_MAX_MINUTES = Long.parseLong(
                PROPERTIES.getProperty(
                        "duration.transport.maxMinutes", "720"));

        if (TRANSPORT_MIN_MINUTES <= 0
                || TRANSPORT_MAX_MINUTES < TRANSPORT_MIN_MINUTES
                || TRANSPORT_MAX_MINUTES > 1440) {

            throw new IllegalArgumentException(
                    "Invalid transport parking duration");
        }

        // 4. Concurrent users
        MAX_CONCURRENT_USERS = Integer.parseInt(
                PROPERTIES.getProperty(
                        "users.maxConcurrent", "1000"));

        if (MAX_CONCURRENT_USERS <= 0) {
            throw new IllegalArgumentException(
                    "Maximum concurrent users must be positive");
        }

        // 5. Wrong parking probability
        WRONG_PARKING_PERCENT = Integer.parseInt(
                PROPERTIES.getProperty(
                        "anomaly.wrongParkingPercent", "2"));

        if (WRONG_PARKING_PERCENT < 0
                || WRONG_PARKING_PERCENT > 100) {

            throw new IllegalArgumentException(
                    "Invalid wrong parking probability");
        }

        // 6. Entry delay simulation
        ENTRY_DELAY_PERCENT = Integer.parseInt(
                PROPERTIES.getProperty(
                        "anomaly.entryDelayPercent", "1"));

        ENTRY_NORMAL_MIN_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "entry.normal.minSeconds", "45"));

        ENTRY_NORMAL_MAX_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "entry.normal.maxSeconds", "150"));

        ENTRY_DELAY_MIN_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "entry.delay.minSeconds", "600"));

        ENTRY_DELAY_MAX_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "entry.delay.maxSeconds", "1800"));

        if (ENTRY_DELAY_PERCENT < 0
                || ENTRY_DELAY_PERCENT > 100
                || ENTRY_NORMAL_MIN_SECONDS <= 0
                || ENTRY_NORMAL_MAX_SECONDS < ENTRY_NORMAL_MIN_SECONDS
                || ENTRY_DELAY_MIN_SECONDS <= ENTRY_NORMAL_MAX_SECONDS
                || ENTRY_DELAY_MAX_SECONDS < ENTRY_DELAY_MIN_SECONDS
                || ENTRY_DELAY_MAX_SECONDS == Long.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "Invalid entry delay configuration");
        }

        // 7. Exit delay simulation
        EXIT_DELAY_PERCENT = Integer.parseInt(
                PROPERTIES.getProperty(
                        "anomaly.exitDelayPercent", "1"));

        EXIT_NORMAL_MIN_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "exit.normal.minSeconds", "60"));

        EXIT_NORMAL_MAX_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "exit.normal.maxSeconds", "180"));

        EXIT_DELAY_MIN_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "exit.delay.minSeconds", "600"));

        EXIT_DELAY_MAX_SECONDS = Long.parseLong(
                PROPERTIES.getProperty(
                        "exit.delay.maxSeconds", "1800"));

        if (EXIT_DELAY_PERCENT < 0
                || EXIT_DELAY_PERCENT > 100
                || EXIT_NORMAL_MIN_SECONDS <= 0
                || EXIT_NORMAL_MAX_SECONDS < EXIT_NORMAL_MIN_SECONDS
                || EXIT_DELAY_MIN_SECONDS <= EXIT_NORMAL_MAX_SECONDS
                || EXIT_DELAY_MAX_SECONDS < EXIT_DELAY_MIN_SECONDS
                || EXIT_DELAY_MAX_SECONDS == Long.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "Invalid exit delay configuration");
        }

        // 8. Overstay simulation
        OVERSTAY_PERCENT = Integer.parseInt(
                PROPERTIES.getProperty(
                        "anomaly.overstayPercent", "2"));

        OVERSTAY_MIN_MINUTES = Long.parseLong(
                PROPERTIES.getProperty(
                        "overstay.minMinutes", "30"));

        OVERSTAY_MAX_MINUTES = Long.parseLong(
                PROPERTIES.getProperty(
                        "overstay.maxMinutes", "180"));

        if (OVERSTAY_PERCENT < 0
                || OVERSTAY_PERCENT > 100
                || OVERSTAY_MIN_MINUTES <= 0
                || OVERSTAY_MAX_MINUTES < OVERSTAY_MIN_MINUTES
                || OVERSTAY_MAX_MINUTES > Long.MAX_VALUE / 60) {

            throw new IllegalArgumentException(
                    "Invalid overstay configuration");
        }

        ANOMALY_ENABLED = Boolean.parseBoolean(
                PROPERTIES.getProperty(
                        "anomaly.enabled", "true"));
    }

    // 2. Zone distribution
    public static double getZoneWeight(
            String airportId, String zoneId) {

        String key = "zone." + airportId + "." + zoneId;

        double weight = Double.parseDouble(
                PROPERTIES.getProperty(key, "10"));

        if (!Double.isFinite(weight) || weight < 0) {
            throw new IllegalArgumentException(
                    "Invalid zone weight: " + key);
        }

        return weight;
    }

    // Load a parking duration category
    private static DurationBand loadBand(
            String name,
            double defaultWeight,
            long defaultMin,
            long defaultMax) {

        return loadBand(
                PROPERTIES, name,
                defaultWeight, defaultMin, defaultMax);
    }

    private static DurationBand loadBand(
            Properties source,
            String name,
            double defaultWeight,
            long defaultMin,
            long defaultMax) {

        String prefix = "duration." + name + ".";

        double weight = Double.parseDouble(
                source.getProperty(
                        prefix + "weight",
                        String.valueOf(defaultWeight)));

        long min = Long.parseLong(
                source.getProperty(
                        prefix + "minMinutes",
                        String.valueOf(defaultMin)));

        long max = Long.parseLong(
                source.getProperty(
                        prefix + "maxMinutes",
                        String.valueOf(defaultMax)));

        if (!Double.isFinite(weight)
                || weight < 0
                || min <= 0
                || max < min
                || max > Long.MAX_VALUE / 60) {

            throw new IllegalArgumentException(
                    "Invalid duration configuration: " + name);
        }

        return new DurationBand(weight, min, max);
    }

    // Generate parking duration in seconds
    public static long generateParkingDuration(
            SplittableRandom random,
            boolean professionalTransport) {

        // Professional transport operators
        if (professionalTransport) {
            return random.nextLong(
                    TRANSPORT_MIN_MINUTES,
                    TRANSPORT_MAX_MINUTES + 1) * 60;
        }

        DurationBand[] bands = DURATION_BANDS;

        double totalWeight = 0;

        for (DurationBand band : bands) {
            totalWeight += band.weight();
        }

        double value = random.nextDouble(totalWeight);

        DurationBand lastPositive = null;

        for (DurationBand band : bands) {

            if (band.weight() <= 0) {
                continue;
            }

            lastPositive = band;

            if (value < band.weight()) {
                return random.nextLong(
                        band.minMinutes(),
                        band.maxMinutes() + 1) * 60;
            }

            value -= band.weight();
        }

        return random.nextLong(
                lastPositive.minMinutes(),
                lastPositive.maxMinutes() + 1) * 60;
    }

    private record DurationBand(
            double weight,
            long minMinutes,
            long maxMinutes) {
    }

    private SimulationConfig() {
    }

    public static long generateEntryTravelTime(
            SplittableRandom random) {

        boolean delayed = shouldGenerateAnomaly(
                AnomalyType.ENTRY_DELAY, random);

        if (delayed) {
            return random.nextLong(
                    ENTRY_DELAY_MIN_SECONDS,
                    ENTRY_DELAY_MAX_SECONDS + 1);
        }

        return random.nextLong(
                ENTRY_NORMAL_MIN_SECONDS,
                ENTRY_NORMAL_MAX_SECONDS + 1);
    }

    public static long generateExitTravelTime(
            SplittableRandom random) {

        boolean delayed = shouldGenerateAnomaly(
                AnomalyType.EXIT_DELAY, random);

        if (delayed) {
            return random.nextLong(
                    EXIT_DELAY_MIN_SECONDS,
                    EXIT_DELAY_MAX_SECONDS + 1);
        }

        return random.nextLong(
                EXIT_NORMAL_MIN_SECONDS,
                EXIT_NORMAL_MAX_SECONDS + 1);
    }

    public static long generateActualParkingDuration(
            SplittableRandom random,
            long expectedSeconds) {

        boolean overstay = shouldGenerateAnomaly(
                AnomalyType.OVERSTAY, random);

        if (!overstay) {
            return expectedSeconds;
        }

        long extraSeconds = random.nextLong(
                OVERSTAY_MIN_MINUTES,
                OVERSTAY_MAX_MINUTES + 1) * 60;

        return Math.addExact(
                expectedSeconds, extraSeconds);
    }

    public static int getAnomalyProbability(
            AnomalyType type) {

        return switch (type) {
            case WRONG_PARKING -> WRONG_PARKING_PERCENT;
            case ENTRY_DELAY -> ENTRY_DELAY_PERCENT;
            case EXIT_DELAY -> EXIT_DELAY_PERCENT;
            case OVERSTAY -> OVERSTAY_PERCENT;
        };
    }

    public static boolean shouldGenerateAnomaly(
            AnomalyType type,
            SplittableRandom random) {

        return ANOMALY_ENABLED
                && random.nextInt(100)
                < getAnomalyProbability(type);
    }

    // Apply UI settings dynamically
    public static synchronized void applySettings(
            Map<String, String> values) {

        Properties candidate = new Properties();
        candidate.putAll(PROPERTIES);

        values.forEach(candidate::setProperty);

        // 1. Arrival frequency
        long arrivalMin = Long.parseLong(
                candidate.getProperty("arrival.minSeconds", "6"));

        long arrivalMax = Long.parseLong(
                candidate.getProperty("arrival.maxSeconds", "24"));

        if (arrivalMin <= 0
                || arrivalMax < arrivalMin
                || arrivalMax == Long.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Invalid arrival interval");
        }

        // 2. Parking duration distribution
        DurationBand[] bands = {
                loadBand(candidate, "short", 85, 30, 1439),
                loadBand(candidate, "medium", 10, 1440, 4320),
                loadBand(candidate, "long", 4, 4321, 10080),
                loadBand(candidate, "extended", 1, 10081, 43200)
        };

        double totalWeight = 0;

        for (DurationBand band : bands) {
            totalWeight += band.weight();
        }

        if (!Double.isFinite(totalWeight) || totalWeight <= 0) {
            throw new IllegalArgumentException(
                    "Invalid total duration weight");
        }

        // 3. Transport duration
        long transportMin = Long.parseLong(
                candidate.getProperty(
                        "duration.transport.minMinutes", "30"));

        long transportMax = Long.parseLong(
                candidate.getProperty(
                        "duration.transport.maxMinutes", "720"));

        if (transportMin <= 0
                || transportMax < transportMin
                || transportMax > 1440) {
            throw new IllegalArgumentException(
                    "Invalid transport parking duration");
        }

        // 4. Concurrent users
        int maxUsers = Integer.parseInt(
                candidate.getProperty(
                        "users.maxConcurrent", "1000"));

        if (maxUsers <= 0) {
            throw new IllegalArgumentException(
                    "Maximum concurrent users must be positive");
        }

        // 5. Anomaly probabilities
        int wrong = probability(
                candidate, "anomaly.wrongParkingPercent", "2");

        int entry = probability(
                candidate, "anomaly.entryDelayPercent", "1");

        int exit = probability(
                candidate, "anomaly.exitDelayPercent", "1");

        int overstay = probability(
                candidate, "anomaly.overstayPercent", "2");

        // 6. Entry duration
        long entryNormalMin = positiveNumber(
                candidate, "entry.normal.minSeconds", "45");

        long entryNormalMax = positiveNumber(
                candidate, "entry.normal.maxSeconds", "150");

        long entryDelayMin = positiveNumber(
                candidate, "entry.delay.minSeconds", "600");

        long entryDelayMax = positiveNumber(
                candidate, "entry.delay.maxSeconds", "1800");

        validateTravel(
                entryNormalMin, entryNormalMax,
                entryDelayMin, entryDelayMax, "entry");

        // 7. Exit duration
        long exitNormalMin = positiveNumber(
                candidate, "exit.normal.minSeconds", "60");

        long exitNormalMax = positiveNumber(
                candidate, "exit.normal.maxSeconds", "180");

        long exitDelayMin = positiveNumber(
                candidate, "exit.delay.minSeconds", "600");

        long exitDelayMax = positiveNumber(
                candidate, "exit.delay.maxSeconds", "1800");

        validateTravel(
                exitNormalMin, exitNormalMax,
                exitDelayMin, exitDelayMax, "exit");

        // 8. Overstay duration
        long overstayMin = positiveNumber(
                candidate, "overstay.minMinutes", "30");

        long overstayMax = positiveNumber(
                candidate, "overstay.maxMinutes", "180");

        if (overstayMax < overstayMin
                || overstayMax > Long.MAX_VALUE / 60) {
            throw new IllegalArgumentException(
                    "Invalid overstay configuration");
        }

        // 9. Zone distribution
        for (String key : candidate.stringPropertyNames()) {
            if (key.startsWith("zone.")) {

                double weight = Double.parseDouble(
                        candidate.getProperty(key));

                if (!Double.isFinite(weight) || weight < 0) {
                    throw new IllegalArgumentException(
                            "Invalid zone weight: " + key);
                }
            }
        }

        boolean anomalyEnabled = Boolean.parseBoolean(
                candidate.getProperty("anomaly.enabled", "true"));

        // Apply validated configuration
        ARRIVAL_MIN_SECONDS = arrivalMin;
        ARRIVAL_MAX_SECONDS = arrivalMax;

        DURATION_BANDS = bands;

        TRANSPORT_MIN_MINUTES = transportMin;
        TRANSPORT_MAX_MINUTES = transportMax;

        MAX_CONCURRENT_USERS = maxUsers;

        WRONG_PARKING_PERCENT = wrong;

        ENTRY_DELAY_PERCENT = entry;
        ENTRY_NORMAL_MIN_SECONDS = entryNormalMin;
        ENTRY_NORMAL_MAX_SECONDS = entryNormalMax;
        ENTRY_DELAY_MIN_SECONDS = entryDelayMin;
        ENTRY_DELAY_MAX_SECONDS = entryDelayMax;

        EXIT_DELAY_PERCENT = exit;
        EXIT_NORMAL_MIN_SECONDS = exitNormalMin;
        EXIT_NORMAL_MAX_SECONDS = exitNormalMax;
        EXIT_DELAY_MIN_SECONDS = exitDelayMin;
        EXIT_DELAY_MAX_SECONDS = exitDelayMax;

        OVERSTAY_PERCENT = overstay;
        OVERSTAY_MIN_MINUTES = overstayMin;
        OVERSTAY_MAX_MINUTES = overstayMax;

        ANOMALY_ENABLED = anomalyEnabled;

        // Replace properties atomically
        PROPERTIES = candidate;
        System.out.println("===== USER SETTINGS =====");

        System.out.println(
                "Max concurrent users: " + MAX_CONCURRENT_USERS);

        System.out.println(
                "Wrong parking probability: " + WRONG_PARKING_PERCENT);

        System.out.println(
                "Entry delay probability: " + ENTRY_DELAY_PERCENT);

        System.out.println(
                "Arrival interval: "
                        + ARRIVAL_MIN_SECONDS + " - "
                        + ARRIVAL_MAX_SECONDS);

        System.out.println("=========================");
    }

    private static int probability(
            Properties source,
            String key,
            String defaultValue) {

        int value = Integer.parseInt(
                source.getProperty(key, defaultValue));

        if (value < 0 || value > 100) {
            throw new IllegalArgumentException(
                    key + " must be between 0 and 100");
        }

        return value;
    }

    private static long positiveNumber(
            Properties source,
            String key,
            String defaultValue) {

        long value = Long.parseLong(
                source.getProperty(key, defaultValue));

        if (value <= 0) {
            throw new IllegalArgumentException(
                    "Invalid value: " + key);
        }

        return value;
    }

    private static void validateTravel(
            long normalMin,
            long normalMax,
            long delayMin,
            long delayMax,
            String name) {

        if (normalMax < normalMin
                || delayMin <= normalMax
                || delayMax < delayMin
                || delayMax == Long.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "Invalid " + name + " travel duration");
        }
    }
}
