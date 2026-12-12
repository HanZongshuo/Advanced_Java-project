/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.sql.SQLException;
import org.example.application.port.ParkingStore;

public final class ZoneOccupancyAlerts {
    private ZoneOccupancyAlerts() { }
    public static void update(ParkingStore store,long run,long at,int threshold) throws SQLException {
        if(threshold<1 || threshold>100) throw new IllegalArgumentException("Invalid warning threshold");
        for(var load:store.zoneLoads(run,at)) {
            boolean previous=store.warningActive(run,load.zone());
            boolean warning=load.capacity()>0 && 100L*load.committed()>=(long)threshold*load.capacity();
            if(warning && !previous) store.zoneNotice(run,at,load);
            if(warning!=previous) store.warningActive(run,load.zone(),warning);
        }
    }
}
