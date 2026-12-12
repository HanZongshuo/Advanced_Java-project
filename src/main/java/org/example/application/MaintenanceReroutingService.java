/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.sql.SQLException;
import java.util.Set;
import org.example.application.port.ParkingStore;
import org.example.model.AirportConfiguration;
import org.example.model.ParkingSpot.SpotStatus;

/** Selects and reserves replacement capacity. The event adapter owns retries and travel timing. */
public final class MaintenanceReroutingService {
    public record Decision(boolean restricted,String replacement) { }
    private final SpotAllocator allocator;
    public MaintenanceReroutingService(AirportConfiguration airport) { allocator=new SpotAllocator(airport); }
    public Decision redirect(ParkingStore store,long run,long at,long session,String oldSpot,Set<String> held,Set<String> closedLanes)
            throws SQLException {
        if(!store.restricted(run,oldSpot)) return new Decision(false,null);
        var request=store.pendingRequest(run,session);
        var states=store.spotStates();
        for(String spot:held) states.replace(spot,SpotStatus.AVAILABLE,SpotStatus.BOOKED);
        var replacement=allocator.recommend(request,at,states,null,closedLanes,store.accessible(run,request,at));
        if(replacement!=null) {
            if(!store.changeSpot(replacement.spotId(),SpotStatus.AVAILABLE,SpotStatus.PENDING)) throw new SQLException("Replacement bay changed");
            store.reassign(session,oldSpot,replacement);
            if(states.get(oldSpot)==SpotStatus.PENDING && !store.changeSpot(oldSpot,SpotStatus.PENDING,SpotStatus.UNAVAILABLE))
                throw new SQLException("Original assigned bay changed");
        }
        String target=replacement==null ? null : replacement.spotId();
        store.recordReroute(run,at,oldSpot,session,target);
        return new Decision(true,target);
    }
}
