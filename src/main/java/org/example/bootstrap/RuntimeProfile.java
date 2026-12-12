/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.bootstrap;

import java.util.Objects;
import java.util.function.Supplier;
import org.example.device.EntryGate;
import org.example.device.ExitGate;
import org.example.device.ParkingSpotDevice;
import org.example.maintenance.DeviceGateway;
import org.example.settlement.PaymentGateway;
import org.example.simulation.SimulationRunner;
import org.example.time.TimeController;

/** One application's adapters. A profile is shared by playback, maintenance and payment windows. */
public record RuntimeProfile(EntryGate entryGate, ParkingSpotDevice spotDevice, ExitGate exitGate,
        PaymentGateway payments, DeviceGateway maintenance, Supplier<TimeController> clocks) {
    public RuntimeProfile {
        Objects.requireNonNull(entryGate); Objects.requireNonNull(spotDevice); Objects.requireNonNull(exitGate);
        Objects.requireNonNull(payments); Objects.requireNonNull(maintenance); Objects.requireNonNull(clocks);
    }
    public SimulationRunner newRunner() { return new SimulationRunner(entryGate, spotDevice, exitGate, payments); }
    public TimeController newClock() { return Objects.requireNonNull(clocks.get(), "Clock provider returned null"); }
}
