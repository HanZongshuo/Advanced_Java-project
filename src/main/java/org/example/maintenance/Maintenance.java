/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance;

import java.util.List;

public final class Maintenance {
    private Maintenance() { }
    public record Bay(long run, long at, String spot, String zone, String physical, boolean cameraOk,
            boolean sensorOk, boolean manualClosed, boolean repairHold, long revision, String message) {
        public boolean restricted() { return !cameraOk || !sensorOk || manualClosed || repairHold; }
        public boolean closed() { return restricted() || physical.equals("UNAVAILABLE"); }
        public String access() { return !cameraOk || !sensorOk ? "DEVICE FAULT" : manualClosed ? "MANUAL CLOSURE" : repairHold ? "READY TO REOPEN" : physical.equals("UNAVAILABLE") ? "UNAVAILABLE" : "OPEN"; }
    }
    public record Result(String id, String status, long run, long at, String spot, String message) { }
    public record History(String id, long at, String kind, String component, String status, String message, Long session, String target) { }
    public record Fault(long id, long at, String spot, String component, String reason) { }
    public record Page(List<Bay> bays, long total, long restricted, long faulty, List<Fault> upcoming) { }
}
