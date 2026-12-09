/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

import org.example.simulation.ArrivalSimulator;

public interface EntryGate {
    ArrivalSimulator.Request capture(ArrivalSimulator.Request request);
    void open();
    void close();
    boolean isOpen();
}