/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation.demo;

import org.example.maintenance.DeviceGateway;
public final class SimulatedDeviceGateway implements DeviceGateway {
    private final DeviceOutcome outcome;
    public SimulatedDeviceGateway() { this(DeviceOutcome.PASS); }
    public SimulatedDeviceGateway(DeviceOutcome outcome) { this.outcome=java.util.Objects.requireNonNull(outcome); }
    public SimulatedDeviceGateway withOutcome(DeviceOutcome selected) { return new SimulatedDeviceGateway(selected); }
    @Override public Response selfTest(Request request) {
        boolean healthy=outcome==DeviceOutcome.PASS;
        return new Response(healthy,request.component()+(healthy ? " self-test passed" : " self-test failed"));
    }
}
