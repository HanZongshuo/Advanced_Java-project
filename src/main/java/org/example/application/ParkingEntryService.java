/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import org.example.device.EntryGate;
import org.example.model.AirportConfiguration;
import org.example.model.AllocationRequest;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.User.UserType;

/** Processes observed entry requests without choosing or scheduling simulated arrivals. */
public final class ParkingEntryService {
    public record Hold(long id, String spotId, String plate) { }
    public record Admission(AllocationRequest request, SpotAllocator.Recommendation recommendation, String rejection) { }
    private final EntryRequestResolver resolver;
    private final SpotAllocator allocator;
    private final EntryGate entryGate;
    private final org.example.application.port.ParkingStore.Factory stores;

    public ParkingEntryService(AirportConfiguration airport, EntryGate entryGate, org.example.application.port.ParkingStore.Factory stores) {
        resolver = new EntryRequestResolver(airport, stores);
        this.stores = java.util.Objects.requireNonNull(stores);
        allocator = new SpotAllocator(airport);
        this.entryGate = java.util.Objects.requireNonNull(entryGate);
    }

    public Admission admit(Connection connection, long run, long number, long at, EntryGate.Reading reading,
            AllocationRequest fallback, Map<String, Hold> holds, Hold booking, Set<String> closedLanes) throws SQLException {
        AllocationRequest request = fallback;
        String rejection;
        try {
            request = resolver.resolve(connection, run, at, reading, fallback);
            rejection = rejectionReason(stores.open(connection), run, request);
        } catch (IllegalArgumentException invalidInput) {
            rejection = invalidInput.getMessage();
        }
        if (rejection == null && booking != null && !booking.plate().equals(request.driver().plate()))
            rejection = "RESERVATION_PLATE_MISMATCH";
        String plate = request.driver().plate();
        if (rejection == null && booking == null && holds.values().stream().anyMatch(h -> h.plate().equals(plate)))
            rejection = "VEHICLE_HAS_PENDING_RESERVATION";
        SpotAllocator.Recommendation recommendation = null;
        if (rejection == null) {
            recommendation = reserve(stores.open(connection), run, allocator, request, at, holds.keySet(),
                    booking == null ? null : booking.spotId(), closedLanes);
            if (recommendation == null) rejection = "NO_ELIGIBLE_SPACE";
        }
        stores.open(connection).saveRequest(run, number, at, request, recommendation, rejection);
        if (recommendation != null) {
            entryGate.open(reading.gateId());
            try {
                if (!entryGate.isOpen(reading.gateId())) throw new SQLException("Entry gate did not open");
            } finally {
                entryGate.close(reading.gateId());
            }
        }
        stores.open(connection).recordEntry(run, number, at, reading, recommendation != null);
        if (booking != null) {
            var store = stores.open(connection);
            store.closeReservation(run, booking.id(), at, recommendation != null);
            if (recommendation != null && !recommendation.spotId().equals(booking.spotId()))
                store.recordReroute(run, at, booking.spotId(), store.session(run, number).id(), recommendation.spotId());
        }
        return new Admission(request, recommendation, rejection);
    }

    public static String rejectionReason(org.example.application.port.ParkingStore store, long runId, AllocationRequest request)
            throws SQLException {
        var driver = request.driver();
        if (!driver.identityActive()) {
            return "IDENTITY_INACTIVE";
        }
        if (driver.category() == UserType.PROFESSIONAL_TRANSPORT_OPERATOR && !request.subscriptionValid()) {
            return "PROFESSIONAL_SUBSCRIPTION_REQUIRED";
        }
        return store.activeVehicle(runId,driver.plate()) ? "VEHICLE_ALREADY_INSIDE" : null;
    }

    private static SpotAllocator.Recommendation reserve(org.example.application.port.ParkingStore store, long run, SpotAllocator allocator,
            AllocationRequest request, long time, Set<String> holds, String bookedSpot, Set<String> closedLanes)
            throws SQLException {
        for (int attempt = 0; attempt < 3; attempt++) {
            var states = store.spotStates();
            for (String spot : holds) {
                if (!spot.equals(bookedSpot)) {
                    states.replace(spot, SpotStatus.AVAILABLE, SpotStatus.BOOKED);
                }
            }
            if (bookedSpot != null && states.get(bookedSpot) == SpotStatus.UNAVAILABLE)
                bookedSpot = null;
            boolean accessibleAuthorized=store.accessible(run,request,time);
            var recommendation = allocator.recommend(request, time, states, bookedSpot, closedLanes,accessibleAuthorized);
            if (recommendation == null || store.changeSpot( recommendation.spotId(),
                    SpotStatus.AVAILABLE, SpotStatus.PENDING)) {
                return recommendation;
            }
        }
        throw new SQLException("Parking allocation changed concurrently; arrival remains pending");
    }

}
