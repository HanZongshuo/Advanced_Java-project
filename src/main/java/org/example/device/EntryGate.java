package org.example.device;

import org.example.simulation.ArrivalSimulator;

public interface EntryGate {

    ArrivalSimulator.Request capture(
            ArrivalSimulator.Request request);

    void open();

    void close();

    boolean isOpen();
}