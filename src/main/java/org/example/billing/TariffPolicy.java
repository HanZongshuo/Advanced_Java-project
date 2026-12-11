/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Immutable, versioned tariffs. Monetary examples are configuration, not course requirements. */
public record TariffPolicy(String id, String currency, String description, boolean demonstration,
        List<Band> hourlyBands, List<Band> dailyBands, BigDecimal weeklyPrice,
        boolean capHourlyAtFirstDay, boolean capDailyAtWeek) {

    public record Band(long through, BigDecimal unitPrice) {
        public Band {
            if (through <= 0) throw new IllegalArgumentException("Band limit must be positive");
            unitPrice = money(unitPrice);
        }
    }

    public TariffPolicy {
        if (id == null || id.isBlank() || id.length() > 80 || description == null || description.isBlank()
                || description.length() > 255 || currency == null || !currency.matches("[A-Z]{3}"))
            throw new IllegalArgumentException("Invalid tariff identity, description or currency");
        hourlyBands = checkedBands(hourlyBands);
        dailyBands = checkedBands(dailyBands);
        weeklyPrice = money(weeklyPrice);
    }

    public static TariffPolicy loadDefault() throws IOException {
        try (InputStream input = TariffPolicy.class.getResourceAsStream("/billing-rates.properties")) {
            if (input == null) throw new IOException("Missing billing-rates.properties");
            return load(input);
        }
    }

    public static TariffPolicy load(InputStream input) throws IOException {
        Properties values = new Properties();
        values.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        try {
            return new TariffPolicy(required(values, "policy.id"), required(values, "currency"),
                    required(values, "description"), flag(values, "demonstration"),
                    parseBands(required(values, "hourly.bands")), parseBands(required(values, "daily.bands")),
                    new BigDecimal(required(values, "weekly.price")), flag(values, "cap.hourly.at.first.day"),
                    flag(values, "cap.daily.at.week"));
        } catch (IllegalArgumentException | ArithmeticException e) { throw new IOException("Invalid billing policy: " + e.getMessage(), e); }
    }

    /** Stored on each invoice so subsequent configuration edits cannot rewrite its calculation. */
    public String snapshot() {
        return "policy.id=" + id + "\ncurrency=" + currency + "\ndescription=" + description
                + "\ndemonstration=" + demonstration + "\nhourly.bands=" + bandsText(hourlyBands)
                + "\ndaily.bands=" + bandsText(dailyBands) + "\nweekly.price=" + weeklyPrice.toPlainString()
                + "\ncap.hourly.at.first.day=" + capHourlyAtFirstDay + "\ncap.daily.at.week=" + capDailyAtWeek;
    }

    static BigDecimal charge(long units, List<Band> bands) {
        BigDecimal amount = new BigDecimal("0.00");
        long previous = 0;
        for (Band band : bands) {
            long count = Math.max(0, Math.min(units, band.through()) - previous);
            amount = amount.add(band.unitPrice().multiply(BigDecimal.valueOf(count)));
            if (units <= band.through()) break;
            previous = band.through();
        }
        return amount;
    }

    private static BigDecimal money(BigDecimal value) {
        if (value == null || value.signum() < 0 || value.compareTo(new BigDecimal("1000000000")) > 0)
            throw new IllegalArgumentException("Tariff prices must be between 0 and 1000000000");
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static List<Band> checkedBands(List<Band> bands) {
        if (bands == null || bands.isEmpty()) throw new IllegalArgumentException("Rate bands are required");
        bands = List.copyOf(bands);
        long previous = 0;
        for (Band band : bands) {
            if (band.through() <= previous) throw new IllegalArgumentException("Rate band limits must increase");
            previous = band.through();
        }
        if (previous != Long.MAX_VALUE) throw new IllegalArgumentException("Last rate band must end with *");
        return bands;
    }

    private static List<Band> parseBands(String text) {
        List<Band> bands = new ArrayList<>();
        for (String item : text.split(",")) {
            String[] pair = item.trim().split(":", -1);
            if (pair.length != 2) throw new IllegalArgumentException("Expected through:price in rate band");
            long through = pair[0].trim().equals("*") ? Long.MAX_VALUE : Long.parseLong(pair[0].trim());
            bands.add(new Band(through, new BigDecimal(pair[1].trim())));
        }
        return bands;
    }

    private static String bandsText(List<Band> bands) {
        return String.join(",", bands.stream().map(band -> (band.through() == Long.MAX_VALUE ? "*" : band.through())
                + ":" + band.unitPrice().toPlainString()).toList());
    }

    private static String required(Properties values, String key) {
        String value = values.getProperty(key, "").trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Missing " + key);
        if (value.contains("\n") || value.contains("\r")) throw new IllegalArgumentException("Multiline values are not supported");
        return value;
    }

    private static boolean flag(Properties values, String key) {
        String value = required(values, key);
        if (!value.equals("true") && !value.equals("false")) throw new IllegalArgumentException("Expected true/false for " + key);
        return Boolean.parseBoolean(value);
    }
}
