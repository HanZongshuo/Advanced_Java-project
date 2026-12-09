/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.SplittableRandom;
import org.example.model.AirportConfiguration;

public record ScenarioSettings(int minArrival, int maxArrival, int maxConcurrent, Map<String, Integer> zones,
        List<Stay> stays, int wrongParking, int entryDelay, int exitDelay, int overstay) {
    public static final List<String> STAY_NAMES = List.of("Short", "Medium", "Long", "Extended");
    public record Stay(int weight, int minMinutes, int maxMinutes) {
        public Stay {
            if (weight < 0 || weight > 100 || minMinutes < 1 || maxMinutes < minMinutes || maxMinutes > 43_200) {
                throw new IllegalArgumentException("Invalid parking duration band");
            }
        }
    }

    public ScenarioSettings {
        zones = Map.copyOf(zones);
        stays = List.copyOf(stays);
        if (minArrival < 1 || maxArrival < minArrival || maxArrival > 86_400 || maxConcurrent < 1) {
            throw new IllegalArgumentException("Use a positive capacity and an arrival interval from 1 to 86400 seconds");
        }
        if (zones.isEmpty() || zones.values().stream().anyMatch(weight -> weight < 0 || weight > 1000)
                || zones.values().stream().mapToLong(Integer::longValue).sum() == 0) {
            throw new IllegalArgumentException("Zone weights must be 0–1000 and at least one must be positive");
        }
        if (stays.size() != STAY_NAMES.size() || stays.stream().mapToLong(Stay::weight).sum() == 0) {
            throw new IllegalArgumentException("At least one stay weight must be positive");
        }
        for (int percent : new int[]{wrongParking, entryDelay, exitDelay, overstay}) {
            if (percent < 0 || percent > 100) {
                throw new IllegalArgumentException("Anomaly probabilities must be 0–100");
            }
        }
    }

    public static ScenarioSettings defaults(AirportConfiguration airport) {
        var weights = new LinkedHashMap<String, Integer>();
        airport.zones().keySet().forEach(zone -> weights.put(zone, 10));
        return new ScenarioSettings(6, 24, 1000, weights,
                List.of(new Stay(85, 30, 1439), new Stay(10, 1440, 4320),
                        new Stay(4, 4321, 10080), new Stay(1, 10081, 43200)), 2, 1, 1, 2);
    }

    long duration(SplittableRandom random, boolean transport) {
        if (transport) return 60 * random.nextLong(30, 721);
        long draw = random.nextLong(stays.stream().mapToLong(Stay::weight).sum());
        for (Stay stay : stays) {
            if (draw < stay.weight()) return 60 * random.nextLong(stay.minMinutes(), stay.maxMinutes() + 1L);
            draw -= stay.weight();
        }
        throw new IllegalStateException("No duration band");
    }

    String zone(AirportConfiguration airport, SplittableRandom random) {
        long draw = random.nextLong(zones.values().stream().mapToLong(Integer::longValue).sum());
        for (String zone : airport.zones().keySet()) {
            int weight = zones.get(zone);
            if (draw < weight) return zone;
            draw -= weight;
        }
        throw new IllegalStateException("No preferred zone");
    }

    boolean occurs(long seed, long number, long salt, int percent) {
        return number > 0 && new SplittableRandom(seed ^ (number * 0x9E3779B97F4A7C15L) ^ salt).nextInt(100) < percent;
    }

    String encode() throws IOException {
        var values = new Properties();
        values.setProperty("arrival.min", Integer.toString(minArrival));
        values.setProperty("arrival.max", Integer.toString(maxArrival));
        values.setProperty("users.max", Integer.toString(maxConcurrent));
        zones.forEach((id, weight) -> values.setProperty("zone." + id, weight.toString()));
        for (int i = 0; i < stays.size(); i++) {
            Stay stay = stays.get(i);
            values.setProperty("stay." + i, stay.weight() + "," + stay.minMinutes() + "," + stay.maxMinutes());
        }
        values.setProperty("wrong", Integer.toString(wrongParking));
        values.setProperty("entry", Integer.toString(entryDelay));
        values.setProperty("exit", Integer.toString(exitDelay));
        values.setProperty("overstay", Integer.toString(overstay));
        var out = new StringWriter();
        values.store(out, null);
        return out.toString();
    }

    static ScenarioSettings decode(String encoded, AirportConfiguration airport) throws IOException {
        var values = new Properties();
        values.load(new StringReader(encoded));
        var zones = new LinkedHashMap<String, Integer>();
        airport.zones().keySet().forEach(id -> zones.put(id, Integer.parseInt(values.getProperty("zone." + id))));
        var stays = java.util.stream.IntStream.range(0, STAY_NAMES.size()).mapToObj(i -> {
            var parts = values.getProperty("stay." + i).split(",");
            return new Stay(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        }).toList();
        return new ScenarioSettings(number(values, "arrival.min"), number(values, "arrival.max"),
                number(values, "users.max"), zones, stays, number(values, "wrong"), number(values, "entry"),
                number(values, "exit"), number(values, "overstay"));
    }

    private static int number(Properties values, String key) {
        return Integer.parseInt(values.getProperty(key));
    }
}
