package org.example.simulation;

import java.util.HashMap;
import java.util.Set;
import org.example.config.AirportLayoutGenerator;
import org.example.config.AirportXmlLoader;
import org.example.model.ParkingSpot.Dimensions;
import org.example.model.ParkingSpot.SpotStatus;
import org.example.model.ParkingSpot.SpotType;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;

public final class VehicleClassificationTest {
    public static void main(String[] args) throws Exception {
        check(request(VehicleType.CAR, 260, 530, 230).vehicleType() == VehicleType.CAR, "exactly at all limits");
        check(request(VehicleType.CAR, 261, 530, 230).vehicleType() == VehicleType.COMMERCIAL, "width exceeds limit");
        check(request(VehicleType.CAR, 260, 531, 230).vehicleType() == VehicleType.COMMERCIAL, "length exceeds limit");
        check(request(VehicleType.CAR, 260, 530, 231).vehicleType() == VehicleType.COMMERCIAL, "height exceeds limit");
        check(request(VehicleType.COMMERCIAL, 200, 515, 230).vehicleType() == VehicleType.CAR, "dimensions decide the class");
        check(request(VehicleType.MOTORCYCLE, 80, 185, 110).vehicleType() == VehicleType.MOTORCYCLE, "motorcycle stays separate");

        try (var input = VehicleClassificationTest.class.getResourceAsStream("/mia-airport.xml")) {
            var airport = new AirportLayoutGenerator().generate(new AirportXmlLoader().load(input));
            var allocator = new SpotAllocator(airport);
            var states = new HashMap<String, SpotStatus>();
            airport.spots().keySet().forEach(id -> states.put(id, SpotStatus.AVAILABLE));

            var van = request(VehicleType.CAR, 200, 515, 240);
            var bay = allocator.recommend(van, 0, states, null, Set.of());
            check(bay != null && airport.spots().get(bay.spotId()).spotType() == SpotType.COMMERCIAL,
                    "a van registered as a car receives a commercial bay");
            check(van.driver().category() == UserType.OCCASIONAL, "vehicle class leaves user category intact");
            check(allocator.recommend(request(VehicleType.CAR, 200, 751, 240), 0, states, null, Set.of()) == null,
                    "an oversized van cannot occupy an undersized commercial bay");
        }
        System.out.println("PASS vehicle classification and MIA bay allocation");
    }

    private static ArrivalSimulator.Request request(VehicleType registered, int width, int length, int height) {
        var driver = new ArrivalSimulator.Driver("USER", "ID", UserType.OCCASIONAL, true, "PLATE", registered,
                null, 0, 0, false);
        var flight = new ArrivalSimulator.FlightChoice(1, "T1", true, 1800, "MIA-TEST", "TEST", "JFK");
        return new ArrivalSimulator.Request(driver, new Dimensions(width, length, height), flight, false,
                false, false, false, 7200, 30, 60);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
