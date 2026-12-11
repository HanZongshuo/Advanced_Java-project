/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

public final class SimulatedExitGate implements ExitGate {

    private boolean open;

    public String capturePlate(String plate) {return plate;}
    public void open() {open = true;}

    public void close() {open = false;}

    public boolean isOpen() {return open;}
}
