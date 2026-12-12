/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.sql.SQLException;
import org.example.application.port.ParkingStore;
import org.example.model.ParkingViolation;

public final class ParkingEnforcementService {
    public enum Check { CHECK_ENTRY, CHECK_EXIT, CHECK_OVERTIME }
    private ParkingEnforcementService() { }
    public static void cancel(ParkingStore store,long run,long number,Check check) throws SQLException { store.cancel(run,number,check); }
    public static void record(ParkingStore store,long run,long number,ParkingViolation type,long at,String plate,String assigned,String observed) throws SQLException {
        store.recordViolation(run,number,type,at,plate,assigned,observed);
    }
    public static void resolve(ParkingStore store,long run,long number,ParkingViolation type,long at) throws SQLException { store.resolveViolation(run,number,type,at); }
    public static String activeWrongSpot(ParkingStore store,long run,long number) throws SQLException { return store.activeWrongSpot(run,number); }
}
