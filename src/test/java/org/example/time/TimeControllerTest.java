/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.time;

import java.util.concurrent.atomic.AtomicLong;

public final class TimeControllerTest {
    private static int checks;

    public static void main(String[] args) {
        var nanos = new AtomicLong();
        TimeController accelerated = new SimulationClock(nanos::get);
        nanos.addAndGet(250_000_000);
        check(accelerated.elapsedSeconds(2) == 0, "retain fractional seconds");
        nanos.addAndGet(250_000_000);
        check(accelerated.elapsedSeconds(2) == 1, "combine fractional intervals");
        nanos.addAndGet(3_500_000_000L);
        check(accelerated.elapsedSeconds(2) == 7, "delayed callbacks include actual elapsed time");
        nanos.addAndGet(100_000_000_000L);
        accelerated.reset();
        nanos.addAndGet(1_000_000_000L);
        check(accelerated.elapsedSeconds(1) == 1, "reset excludes the paused interval");
        nanos.addAndGet(2_000_000_000L);
        check(accelerated.elapsedSeconds(0) == 0, "zero rate consumes elapsed time without advancing");
        nanos.addAndGet(1_000_000_000L);
        check(accelerated.elapsedSeconds(1) == 1, "no catch-up after zero rate");

        TimeController real = new RealTimeClock(nanos::get);
        nanos.addAndGet(2_250_000_000L);
        check(real.elapsedSeconds(300) == 2, "real time ignores the acceleration control");
        nanos.addAndGet(750_000_000L);
        check(real.elapsedSeconds(.5) == 1, "real time retains fractions at different speed selections");

        boolean invalid = false;
        try { accelerated.elapsedSeconds(Double.NaN); } catch (IllegalArgumentException expected) { invalid = true; }
        check(invalid, "invalid multiplier rejected");
        System.out.println("PASS replaceable monotonic clocks: " + checks + " assertions");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
