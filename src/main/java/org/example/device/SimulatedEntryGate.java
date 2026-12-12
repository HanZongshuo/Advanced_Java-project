/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

public class SimulatedEntryGate implements EntryGate {
    private boolean opened = false;

    @Override
    public Reading capture(Reading planned) {
        return planned;
    }
    @Override
    public void open(String gateId) {
        opened = true;
    }
    @Override
    public void close(String gateId) {
        opened = false;
    }
    @Override
    public boolean isOpen(String gateId) {
        return opened;
    }
}
