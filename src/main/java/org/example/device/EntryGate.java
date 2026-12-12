/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.device;

import org.example.model.EntryRequest;
import org.example.model.ParkingSpot.Dimensions;

public interface EntryGate {
    record Reading(String gateId, EntryRequest request, Dimensions dimensions, boolean electric) { }

    Reading capture(Reading planned);
    void open(String gateId);
    void close(String gateId);
    boolean isOpen(String gateId);
}