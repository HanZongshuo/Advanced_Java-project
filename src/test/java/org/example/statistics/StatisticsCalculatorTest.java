/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.statistics;

import static org.example.statistics.ParkingStatistics.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Small, hand-calculated examples for report definitions and time boundaries. */
public final class StatisticsCalculatorTest {
    private static final long BASE = Instant.parse("2026-12-01T00:00:00Z").getEpochSecond();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);
    private static int scenarios, checks;
    public static void main(String[] args) {
        test("known bay-seconds, overall and zone occupancy", StatisticsCalculatorTest::occupancy);
        test("partial-hour totals use elapsed-time weighting", StatisticsCalculatorTest::partial);
        test("carry-in intervals cross midnight without duplicating visits", StatisticsCalculatorTest::carry);
        test("touching and overlapping bay records do not double-count a physical space", StatisticsCalculatorTest::overlap);
        test("UTC daily/monthly visit cohorts include committed clock boundary only", StatisticsCalculatorTest::visits);
        test("completed travel sample counts and invalid times", StatisticsCalculatorTest::travel);
        test("empty future ranges, zero elapsed time and zero capacity", StatisticsCalculatorTest::empty);
        test("filter bounds and invalid intervals", StatisticsCalculatorTest::validation);
        System.out.println("PASS statistics calculator: " + scenarios + " scenarios / " + checks + " assertions");
    }
    private static void test(String name, Runnable work) { work.run(); scenarios++; System.out.println("PASS " + name); }
    private static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    private static Request request(String zone) { return new Request(1, DAY, DAY, zone, OccupancyPeriod.HOUR, VisitPeriod.DAY); }
    private static Report report(Request request, long clock, Map<String, String> spots, List<Session> sessions, List<Interval> intervals) {
        return StatisticsCalculator.calculate(request, new Run(1, BASE, clock), spots, sessions, intervals, List.of());
    }
    private static List<Interval> intervals() { return List.of(new Interval("A1", BASE, BASE + 3600), new Interval("A2", BASE + 1800, BASE + 5400), new Interval("B1", BASE, BASE + 7200)); }
    private static Map<String, String> spots() { return Map.of("A1", "A", "A2", "A", "B1", "B"); }
    private static void occupancy() {
        Report r = report(request(""), BASE + 7200, spots(), List.of(), intervals());
        check(r.occupiedSeconds() == 14400 && r.capacity() == 3, "four bay-hours across three bays");
        check(r.averageOccupancy().equals(new BigDecimal("66.6667")) && r.peak() == 3, "overall average and peak");
        check(r.occupancy().size() == 2 && r.occupancy().getFirst().percent().equals(new BigDecimal("83.3333")), "first hour");
        check(r.occupancy().getLast().percent().equals(new BigDecimal("50.0000")), "second hour");
        Report zone = report(request("A"), BASE + 7200, spots(), List.of(), intervals());
        check(zone.capacity() == 2 && zone.averageOccupancy().equals(new BigDecimal("50.0000")) && zone.peak() == 2, "zone denominator and numerator");
    }
    private static void partial() {
        Report r = report(request(""), BASE + 5400, spots(), List.of(), intervals());
        check(r.occupiedSeconds() == 12600 && r.averageOccupancy().equals(new BigDecimal("77.7778")), "partial window weighted by time, not number of buckets");
        check(r.occupancy().getLast().end() - r.occupancy().getLast().start() == 1800, "partial final bucket duration");
        check(r.occupancy().getLast().percent().equals(new BigDecimal("66.6667")), "partial bucket denominator");
    }
    private static void carry() {
        long midnight = BASE + 86400;
        Request f = new Request(1, DAY.plusDays(1), DAY.plusDays(1), "", OccupancyPeriod.HOUR, VisitPeriod.DAY);
        Session s = new Session(1, "A1", "T1", midnight - 2400, midnight - 1800, midnight + 1800, midnight + 1900, true);
        Report r = report(f, midnight + 3600, Map.of("A1", "A"), List.of(s), List.of(new Interval("A1", s.parked(), s.left())));
        check(r.occupiedSeconds() == 1800 && r.averageOccupancy().equals(new BigDecimal("50.0000")), "carry-in occupancy clipped at midnight");
        check(r.visits() == 0 && r.parkedSamples() == 0, "previous-day arrivals and confirmations not counted twice");
        check(r.exitedSamples() == 1 && r.exitAverage().equals(new BigDecimal("100.00")), "exit cohort belongs to completion day");
    }
    private static void overlap() {
        Report touch = report(request(""), BASE + 3600, Map.of("A1", "A"), List.of(),
                List.of(new Interval("A1", BASE, BASE + 1800), new Interval("A1", BASE + 1800, BASE + 3600)));
        check(touch.occupiedSeconds() == 3600 && touch.peak() == 1, "touching intervals do not overlap");
        Report overlap = report(request(""), BASE + 5400, Map.of("A1", "A"), List.of(),
                List.of(new Interval("A1", BASE, BASE + 3600), new Interval("A1", BASE + 1800, BASE + 5400)));
        check(overlap.occupiedSeconds() == 5400 && overlap.peak() == 1, "overlap merged per physical bay");
        check(overlap.notes().stream().anyMatch(n -> n.contains("Overlapping")), "overlap disclosed");
    }
    private static void visits() {
        long month = Instant.parse("2027-01-01T00:00:00Z").getEpochSecond();
        Run run = new Run(1, BASE, month);
        Request f = new Request(1, LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1), "", OccupancyPeriod.DAY, VisitPeriod.MONTH);
        List<Session> sessions = List.of(new Session(1, "A1", "T1", month - 1, null, null, null, true),
                new Session(2, "B1", "T2", month, null, null, null, true),
                new Session(3, "A1", "T1", month + 1, null, null, null, true),
                new Session(4, "A1", "T1", month - 1, null, null, null, false));
        Report r = StatisticsCalculator.calculate(f, run, spots(), sessions, List.of(), List.of());
        check(r.visits() == 2 && r.terminals().size() == 2, "rejected and future arrivals excluded");
        check(r.terminals().getFirst().period().equals("2026-12") && r.terminals().getLast().period().equals("2027-01"), "UTC month boundary");
        Report zone = StatisticsCalculator.calculate(new Request(1, f.from(), f.through(), "A", f.occupancy(), f.visits()), run, spots(), sessions, List.of(), List.of());
        check(zone.visits() == 1 && zone.terminals().getFirst().terminal().equals("T1"), "visits follow assigned zone");
    }
    private static void travel() {
        List<Session> rows = List.of(new Session(1, "A1", "T1", BASE, BASE + 100, BASE + 300, BASE + 500, true),
                new Session(2, "A2", "T1", BASE + 20, BASE + 220, null, null, true),
                new Session(3, "B1", "T2", BASE + 30, null, null, null, true),
                new Session(4, "B1", "T2", BASE + 500, BASE + 400, BASE + 600, BASE + 590, true),
                new Session(5, "B1", "T2", BASE, BASE + 100, BASE + 300, BASE + 500, false));
        Report r = report(request(""), BASE + 3600, spots(), rows, List.of());
        check(r.parkedSamples() == 2 && r.entryAverage().equals(new BigDecimal("150.00")), "completed valid entry trips only");
        check(r.exitedSamples() == 1 && r.exitAverage().equals(new BigDecimal("200.00")), "completed exit includes actual passage waiting");
        check(r.notes().stream().anyMatch(n -> n.contains("inconsistent travel")), "invalid timestamps disclosed");
    }
    private static void empty() {
        Report zero = report(request(""), BASE, spots(), List.of(), List.of());
        check(zero.averageOccupancy() == null && zero.occupancy().isEmpty(), "zero elapsed time is N/A, not a fictitious zero average");
        check(zero.entryAverage() == null && zero.exitAverage() == null, "no completed samples is N/A");
        Report future = report(new Request(1, DAY.plusDays(1), DAY.plusDays(1), "", OccupancyPeriod.HOUR, VisitPeriod.DAY), BASE + 3600, spots(), List.of(), intervals());
        check(future.occupancy().isEmpty() && future.visits() == 0, "future date range has no observations");
        Report noCapacity = report(request(""), BASE + 3600, Map.of(), List.of(), intervals());
        check(noCapacity.capacity() == 0 && noCapacity.averageOccupancy() == null, "zero-capacity denominator avoided");
    }
    private static void validation() {
        boolean invalid = false; try { new Request(1, DAY.plusDays(1), DAY, "", OccupancyPeriod.HOUR, VisitPeriod.DAY); } catch (IllegalArgumentException expected) { invalid = true; }
        check(invalid, "reversed date range rejected");
        invalid = false; try { new Request(1, DAY, DAY.plusDays(31), "", OccupancyPeriod.HOUR, VisitPeriod.DAY); } catch (IllegalArgumentException expected) { invalid = true; }
        check(invalid, "overlong hourly query rejected");
        check(new Request(1, DAY, DAY.plusDays(365), "", OccupancyPeriod.DAY, VisitPeriod.MONTH).run() == 1, "year of daily reports allowed");
        Report r = report(request(""), BASE + 3600, spots(), List.of(), List.of(new Interval("A1", BASE + 100, BASE)));
        check(r.occupiedSeconds() == 0 && r.notes().stream().anyMatch(n -> n.contains("invalid parking")), "negative interval excluded");
    }
}
