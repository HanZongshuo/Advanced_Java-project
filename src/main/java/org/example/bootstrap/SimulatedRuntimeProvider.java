/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.bootstrap;

import org.example.device.SimulatedEntryGate;
import org.example.device.SimulatedExitGate;
import org.example.device.SimulatedParkingSpotDevice;
import org.example.maintenance.DeviceGateway;
import org.example.settlement.PaymentGateway;
import org.example.time.RealTimeClock;
import org.example.time.SimulationClock;

/** Default classroom wiring; business services never construct simulated adapters themselves. */
public final class SimulatedRuntimeProvider implements RuntimeProvider {
    @Override public RuntimeProfile create() {
        String mode = System.getProperty("parking.clock", "simulation");
        if (!mode.equals("simulation") && !mode.equals("real"))
            throw new IllegalArgumentException("parking.clock must be simulation or real");
        return new RuntimeProfile(new SimulatedEntryGate(), new SimulatedParkingSpotDevice(), new SimulatedExitGate(),
                new org.example.simulation.demo.SimulatedPaymentGateway(), new org.example.simulation.demo.SimulatedDeviceGateway(),
                mode.equals("real") ? RealTimeClock::new : SimulationClock::new);
    }
}
