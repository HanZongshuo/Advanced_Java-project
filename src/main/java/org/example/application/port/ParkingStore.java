/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application.port;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.example.application.ParkingEntryService;
import org.example.application.ParkingEnforcementService.Check;
import org.example.application.ParkingLifecycleService.Session;
import org.example.application.SpotAllocator;
import org.example.device.EntryGate;
import org.example.model.AllocationRequest;
import org.example.model.AllocationRequest.Driver;
import org.example.model.AllocationRequest.FlightChoice;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.ParkingViolation;

/** A store is bound to the caller's transaction. Implementations own all storage queries. */
public interface ParkingStore {
    @FunctionalInterface interface Factory { ParkingStore open(Connection transaction); }
    record ZoneLoad(String zone, int committed, int capacity) { }
    Driver driver(long run, String plate) throws SQLException;
    FlightChoice destination(long run, long at, String value, String direction) throws SQLException;
    boolean activeVehicle(long run, String plate) throws SQLException;
    Map<String, SpotStatus> spotStates() throws SQLException;
    boolean accessible(long run, AllocationRequest request, long at) throws SQLException;
    boolean restricted(long run, String spot) throws SQLException;
    boolean changeSpot(String spot, SpotStatus expected, SpotStatus next) throws SQLException;
    void saveRequest(long run, long number, long at, AllocationRequest request, SpotAllocator.Recommendation recommendation, String rejection) throws SQLException;
    void recordEntry(long run, long number, long at, EntryGate.Reading reading, boolean admitted) throws SQLException;
    void closeReservation(long run, long id, long at, boolean assigned) throws SQLException;
    Session session(long run, long number) throws SQLException;
    void parked(long session, long at) throws SQLException;
    void left(long session, long at) throws SQLException;
    void evaded(long session, long at, long occupiedSeconds) throws SQLException;
    void exited(long session, long at) throws SQLException;
    String airport(long run) throws SQLException;
    void cancel(long run, long number, Check check) throws SQLException;
    void recordViolation(long run, long number, ParkingViolation type, long at, String plate, String assigned, String observed) throws SQLException;
    void resolveViolation(long run, long number, ParkingViolation type, long at) throws SQLException;
    String activeWrongSpot(long run, long number) throws SQLException;
    AllocationRequest pendingRequest(long run, long session) throws SQLException;
    void reassign(long session, String oldSpot, SpotAllocator.Recommendation replacement) throws SQLException;
    void recordReroute(long run, long at, String oldSpot, long session, String replacement) throws SQLException;
    List<ZoneLoad> zoneLoads(long run, long at) throws SQLException;
    boolean warningActive(long run, String zone) throws SQLException;
    void zoneNotice(long run, long at, ZoneLoad load) throws SQLException;
    void warningActive(long run, String zone, boolean active) throws SQLException;
}
