/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.statistics;

import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class ParkingStatistics {
    private ParkingStatistics() { }
    public enum OccupancyPeriod { HOUR, DAY }
    public enum VisitPeriod { DAY, MONTH }
    public record Run(long id, long start, long at) {
        @Override public String toString() { var format = java.time.format.DateTimeFormatter.ofPattern("MMM dd HH:mm", Locale.ENGLISH).withZone(ZoneOffset.UTC); return "Run #" + id + " · " + format.format(Instant.ofEpochSecond(start)) + " – " + format.format(Instant.ofEpochSecond(at)); }
    }
    public record Options(List<Run> runs, List<String> zones) { }
    public record Request(long run, LocalDate from, LocalDate through, String zone, OccupancyPeriod occupancy, VisitPeriod visits) {
        public Request {
            Objects.requireNonNull(from, "Choose a from date"); Objects.requireNonNull(through, "Choose a through date");
            Objects.requireNonNull(occupancy); Objects.requireNonNull(visits);
            zone = zone == null ? "" : zone.strip();
            if (run < 1 || from.isAfter(through)) throw new IllegalArgumentException("Choose a valid run and date range");
            long days = ChronoUnit.DAYS.between(from, through) + 1;
            if (days > 366 || (occupancy == OccupancyPeriod.HOUR && days > 31))
                throw new IllegalArgumentException("Use up to 31 days for hourly reports or 366 days for daily reports");
        }
        public long fromAt() { return from.atStartOfDay(ZoneOffset.UTC).toEpochSecond(); }
        public long untilAt() { return through.plusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond(); }
    }
    public record Session(long id, String spot, String terminal, long arrived, Long parked, Long left, Long exited, boolean admitted) { }
    public record Interval(String spot, long start, long end) { }
    public record Occupancy(long start, long end, long occupiedSeconds, BigDecimal percent, long peak) { }
    public record Visit(String period, String terminal, long count) { }
    public record Travel(String period, long parkedSamples, BigDecimal entryAverage, long exitedSamples, BigDecimal exitAverage) { }
    public record Report(Request request, Run run, long from, long until, int capacity, long occupiedSeconds,
            BigDecimal averageOccupancy, long peak, long visits, long parkedSamples, BigDecimal entryAverage,
            long exitedSamples, BigDecimal exitAverage, List<Occupancy> occupancy, List<Visit> terminals,
            List<Travel> travel, List<String> notes) { }
}
