/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

public interface ExitGate {
    String capturePlate(String plate);

    void open();

    void close();

    boolean isOpen();
}
