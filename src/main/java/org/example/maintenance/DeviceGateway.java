/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance;

/** Physical self-test request and observed result. Simulation controls belong to the device adapter. */
public interface DeviceGateway {
    enum Component { CAMERA, SENSOR }
    record Request(String operationId,String spot,Component component) { }
    record Response(boolean healthy,String diagnostic) { }
    Response selfTest(Request request);
}
