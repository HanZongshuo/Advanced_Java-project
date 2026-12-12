/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

public final class SimulatedExitGate implements ExitGate {

    private boolean open;

    public Reading capture(Reading expected) { return expected; }
    public void open(String gateId) {open = true;}

    public void close(String gateId) {open = false;}

    public boolean isOpen(String gateId) {return open;}
}
