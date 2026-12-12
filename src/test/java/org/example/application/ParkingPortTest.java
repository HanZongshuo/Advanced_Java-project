/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.example.application.port.ParkingStore;
import org.example.config.AirportLayoutGenerator;
import org.example.config.AirportXmlLoader;
import org.example.device.EntryGate;
import org.example.device.SimulatedEntryGate;
import org.example.model.AllocationRequest;
import org.example.model.AllocationRequest.Driver;
import org.example.model.AllocationRequest.FlightChoice;
import org.example.model.EntryRequest;
import org.example.model.ParkingSpot;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.User.UserType;
import org.example.model.Vehicle;
import org.example.model.Vehicle.VehicleType;

/** Real allocation and rerouting rules with an in-memory port and no JDBC connection. */
public final class ParkingPortTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        org.example.model.AirportConfiguration airport;
        try (var input = ParkingPortTest.class.getResourceAsStream("/mia-airport.xml")) {
            airport = new AirportLayoutGenerator().generate(new AirportXmlLoader().load(input));
        }
        String terminal = airport.terminals().keySet().iterator().next();
        var driver = new Driver("PORT-U", "PORT-ID", UserType.OCCASIONAL, true, "PORT-PLATE", VehicleType.CAR,
                null, Long.MIN_VALUE, Long.MIN_VALUE, false);
        var request = new AllocationRequest(driver, new Dimensions(180, 450, 160),
                new FlightChoice(1, terminal, false, 0, null, null, null), false, false, false, false, 120);
        var states = new HashMap<String, SpotStatus>();
        airport.spots().keySet().forEach(spot -> states.put(spot, SpotStatus.AVAILABLE));
        var restricted = new AtomicBoolean(true);
        var assignment = new AtomicReference<String>();
        var recorded = new AtomicReference<AllocationRequest>();
        var audit = new AtomicReference<String>();
        ParkingStore store = (ParkingStore) Proxy.newProxyInstance(ParkingStore.class.getClassLoader(), new Class<?>[]{ParkingStore.class},
                (proxy, method, values) -> switch (method.getName()) {
                    case "driver" -> driver;
                    case "activeVehicle" -> false;
                    case "spotStates" -> new HashMap<>(states);
                    case "accessible" -> true;
                    case "restricted" -> restricted.get();
                    case "pendingRequest" -> request;
                    case "changeSpot" -> states.replace((String) values[0], (SpotStatus) values[1], (SpotStatus) values[2]);
                    case "reassign" -> { assignment.set(((SpotAllocator.Recommendation) values[2]).spotId()); yield null; }
                    case "recordReroute" -> { audit.set((String) values[4]); yield null; }
                    case "saveRequest" -> { recorded.set((AllocationRequest) values[3]); yield null; }
                    case "recordEntry" -> null;
                    default -> throw new AssertionError("Unexpected store operation: " + method.getName());
                });

        var gate = new SimulatedEntryGate();
        var input = new EntryRequest(new Vehicle(driver.plate(), VehicleType.CAR), null, null, terminal, null,
                null, Duration.ofSeconds(120), false, false);
        var admitted = new ParkingEntryService(airport, gate, ignoredTransaction -> store).admit(null, 1, 1, 0,
                new EntryGate.Reading("PORT-IN", input, request.size(), false), request, Map.of(), null, Set.of());
        check(admitted.recommendation() != null && recorded.get().driver().plate().equals(driver.plate()),
                "entry and allocation operate through an injected non-JDBC store");
        check(!gate.isOpen("PORT-IN"), "entry barrier closes after the business operation");
        String old = admitted.recommendation().spotId();
        var rerouting = new MaintenanceReroutingService(airport);
        var waiting = rerouting.redirect(store, 1, 1, 7, old, Set.of(), airport.lanes().keySet());
        check(waiting.restricted() && waiting.replacement() == null, "closed lanes leave the driver waiting safely");
        check(assignment.get() == null && states.get(old) == SpotStatus.PENDING, "waiting retains the original assignment");
        String held = new SpotAllocator(airport).recommend(request, 1, states, null, Set.of(), true).spotId();
        var changed = rerouting.redirect(store, 1, 2, 7, old, Set.of(held), Set.of());
        check(changed.replacement() != null && !changed.replacement().equals(held), "rerouting respects other held reservations");
        check(changed.replacement().equals(assignment.get()) && changed.replacement().equals(audit.get()), "assignment and audit agree");
        check(states.get(old) == SpotStatus.UNAVAILABLE && states.get(changed.replacement()) == SpotStatus.PENDING,
                "failed bay closes and replacement is reserved");
        restricted.set(false);
        check(!rerouting.redirect(store, 1, 3, 7, changed.replacement(), Set.of(), Set.of()).restricted(),
                "healthy assignment requires no simulated movement");
        System.out.println("PASS parking storage port and independent maintenance rules: " + checks + " assertions");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
