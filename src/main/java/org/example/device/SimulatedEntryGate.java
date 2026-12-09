/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

import org.example.simulation.ArrivalSimulator;

public class SimulatedEntryGate implements EntryGate {
    private boolean opened = false;

    @Override
    public ArrivalSimulator.Request capture(ArrivalSimulator.Request request) {return request;}
    @Override
    public void open() {
        opened = true;
    }
    @Override
    public void close() {
        opened = false;
    }
    @Override
    public boolean isOpen() {
        return opened;
    }
}
