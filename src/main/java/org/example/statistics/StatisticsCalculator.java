package org.example.statistics;

import static org.example.statistics.ParkingStatistics.*;
import java.math.*;
import java.time.*;
import java.util.*;

/** Integrates occupied-space seconds; partial buckets are weighted by their actual observed duration. */
public final class StatisticsCalculator {
    private StatisticsCalculator() { }

    public static Report calculate(Request request, Run run, Map<String, String> spots,
            List<Session> sessions, List<Interval> observed, List<String> initialNotes) {
        if (request.run() != run.id()) throw new IllegalArgumentException("Report run mismatch");
        long from = Math.max(request.fromAt(), run.start()), until = Math.min(request.untilAt(), run.at());
        var notes = new LinkedHashSet<>(initialNotes);
        if (request.fromAt() < run.start()) notes.add("The range starts at the first recorded simulation event; earlier time is not extrapolated.");
        if (request.untilAt() > run.at()) notes.add("The last observed period is partial. Future virtual time is excluded.");
        Map<String, String> selected = new HashMap<>();
        spots.forEach((spot, zone) -> { if (request.zone().isEmpty() || request.zone().equals(zone)) selected.put(spot, zone); });
        int capacity = selected.size();
        if (capacity == 0) notes.add("No configured spaces match this zone; occupancy is unavailable.");
        var ranges = new HashMap<String, List<Interval>>();
        long invalid = 0;
        for (Interval i : observed) {
            if (i.end() < i.start()) { invalid++; continue; }
            if (!selected.containsKey(i.spot()) || i.end() <= from || i.start() >= until) continue;
            ranges.computeIfAbsent(i.spot(), id -> new ArrayList<>()).add(new Interval(i.spot(), Math.max(i.start(), from), Math.min(i.end(), until)));
        }
        if (invalid > 0) notes.add(invalid + " invalid parking intervals were excluded.");
        var deltas = new TreeMap<Long, Long>();
        boolean merged = false;
        for (var list : ranges.values()) {
            list.sort(Comparator.comparingLong(Interval::start).thenComparingLong(Interval::end));
            long start = list.getFirst().start(), end = list.getFirst().end();
            for (int n = 1; n < list.size(); n++) {
                Interval next = list.get(n);
                if (next.start() <= end) { if (next.start() < end) merged = true; end = Math.max(end, next.end()); }
                else { add(deltas, start, end); start = next.start(); end = next.end(); }
            }
            add(deltas, start, end);
        }
        if (merged) notes.add("Overlapping records for the same physical bay were merged; a bay is counted once at any instant.");
        var occupancy = new ArrayList<Occupancy>();
        var events = deltas.entrySet().iterator();
        Map.Entry<Long, Long> event = events.hasNext() ? events.next() : null;
        long occupied = 0, area = 0, peak = 0;
        for (long start = from; start < until;) {
            long end = Math.min(until, nextBucket(start, request.occupancy()));
            long cursor = start, bucketArea = 0, bucketPeak = 0;
            while (event != null && event.getKey() <= start) {
                occupied += event.getValue(); event = events.hasNext() ? events.next() : null;
            }
            bucketPeak = Math.max(bucketPeak, occupied);
            while (event != null && event.getKey() < end) {
                bucketArea = Math.addExact(bucketArea, Math.multiplyExact(occupied, event.getKey() - cursor));
                cursor = event.getKey(); occupied += event.getValue(); bucketPeak = Math.max(bucketPeak, occupied);
                event = events.hasNext() ? events.next() : null;
            }
            bucketArea = Math.addExact(bucketArea, Math.multiplyExact(occupied, end - cursor));
            occupancy.add(new Occupancy(start, end, bucketArea, percent(bucketArea, capacity, end - start), bucketPeak));
            area = Math.addExact(area, bucketArea); peak = Math.max(peak, bucketPeak); start = end;
        }
        var visits = new TreeMap<String, Long>();
        var travel = new TreeMap<String, Totals>();
        var all = new Totals(); long visitTotal = 0, badTimes = 0, unknownSpots = 0;
        for (Session s : sessions) {
            if (!s.admitted()) continue;
            if (!spots.containsKey(s.spot())) { unknownSpots++; if (!request.zone().isEmpty()) continue; }
            else if (!selected.containsKey(s.spot())) continue;
            if (inWindow(s.arrived(), request, run)) {
                String terminal = s.terminal() == null ? "Unknown terminal" : s.terminal();
                visits.merge(period(s.arrived(), request.visits()) + "\u0000" + terminal, 1L, Long::sum); visitTotal++;
            }
            if (s.parked() != null && inWindow(s.parked(), request, run)) {
                if (s.parked() >= s.arrived()) {
                    long seconds = s.parked() - s.arrived(); all.entry(seconds);
                    travel.computeIfAbsent(day(s.parked()), p -> new Totals()).entry(seconds);
                } else badTimes++;
            }
            if (s.exited() != null && inWindow(s.exited(), request, run)) {
                if (s.left() != null && s.exited() >= s.left()) {
                    long seconds = s.exited() - s.left(); all.exit(seconds);
                    travel.computeIfAbsent(day(s.exited()), p -> new Totals()).exit(seconds);
                } else badTimes++;
            }
        }
        if (unknownSpots > 0) notes.add(unknownSpots + " admitted sessions have an unknown bay; they are excluded from bay occupancy and zone-filtered metrics.");
        if (badTimes > 0) notes.add(badTimes + " inconsistent travel timestamps were excluded.");
        var terminalRows = new ArrayList<Visit>();
        visits.forEach((key, count) -> { String[] parts = key.split("\u0000", 2); terminalRows.add(new Visit(parts[0], parts[1], count)); });
        var travelRows = new ArrayList<Travel>();
        travel.forEach((period, t) -> travelRows.add(new Travel(period, t.parked, average(t.entry, t.parked), t.exited, average(t.exit, t.exited))));
        return new Report(request, run, from, Math.max(from, until), capacity, area,
                percent(area, capacity, Math.max(0, until - from)), peak, visitTotal, all.parked, average(all.entry, all.parked),
                all.exited, average(all.exit, all.exited), List.copyOf(occupancy), List.copyOf(terminalRows), List.copyOf(travelRows), List.copyOf(notes));
    }

    private static boolean inWindow(long at, Request request, Run run) {
        return at >= Math.max(request.fromAt(), run.start()) && at < request.untilAt() && at <= run.at();
    }
    private static void add(Map<Long, Long> deltas, long start, long end) {
        if (end > start) { deltas.merge(start, 1L, Long::sum); deltas.merge(end, -1L, Long::sum); }
    }
    private static long nextBucket(long at, OccupancyPeriod period) {
        var time = Instant.ofEpochSecond(at).atZone(ZoneOffset.UTC);
        return (period == OccupancyPeriod.HOUR ? time.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1)
                : time.toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC)).toEpochSecond();
    }
    private static String day(long at) { return Instant.ofEpochSecond(at).atZone(ZoneOffset.UTC).toLocalDate().toString(); }
    private static String period(long at, VisitPeriod period) {
        var date = Instant.ofEpochSecond(at).atZone(ZoneOffset.UTC).toLocalDate();
        return period == VisitPeriod.MONTH ? YearMonth.from(date).toString() : date.toString();
    }
    private static BigDecimal percent(long area, int capacity, long duration) {
        return capacity == 0 || duration == 0 ? null : BigDecimal.valueOf(area).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(capacity).multiply(BigDecimal.valueOf(duration)), 4, RoundingMode.HALF_UP);
    }
    private static BigDecimal average(long total, long count) {
        return count == 0 ? null : BigDecimal.valueOf(total).divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
    }
    private static final class Totals {
        long entry, exit, parked, exited;
        void entry(long seconds) { entry = Math.addExact(entry, seconds); parked++; }
        void exit(long seconds) { exit = Math.addExact(exit, seconds); exited++; }
    }
}
