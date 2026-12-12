/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.time;

import java.util.function.LongSupplier;

/** Real-time mode advances one second per elapsed second, regardless of the simulation speed control. */
public final class RealTimeClock implements TimeController {
    private final SimulationClock clock;
    public RealTimeClock() { clock = new SimulationClock(); }
    public RealTimeClock(LongSupplier nanos) { clock = new SimulationClock(nanos); }
    @Override public long elapsedSeconds(double multiplier) { return clock.elapsedSeconds(1); }
    @Override public void reset() { clock.reset(); }
}
