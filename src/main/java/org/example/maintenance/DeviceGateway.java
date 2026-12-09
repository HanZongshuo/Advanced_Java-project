/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance;

/** Replaceable hardware self-test port; the bundled implementation has no real device side effects. */
public interface DeviceGateway {
    enum Component { CAMERA, SENSOR }
    enum Simulation { PASS, FAIL }
    record Request(String spot, Component component, Simulation simulation) { }
    record Response(boolean healthy, String diagnostic) { }
    Response selfTest(Request request);
    static DeviceGateway simulated() {
        return request -> new Response(request.simulation() == Simulation.PASS, request.component() + (request.simulation() == Simulation.PASS ? " self-test passed" : " self-test failed"));
    }
}
