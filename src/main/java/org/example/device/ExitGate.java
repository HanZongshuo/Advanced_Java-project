/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

public interface ExitGate {
    record Reading(String gateId, String plate) { }

    Reading capture(Reading expected);

    void open(String gateId);

    void close(String gateId);

    boolean isOpen(String gateId);
}
