/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

import org.example.model.ParkingSpot.Dimensions;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;

/** Resolved admission data; simulation scheduling is deliberately excluded. */
public record AllocationRequest(Driver driver, Dimensions size, FlightChoice flight, boolean subscriptionValid, boolean electric,
            boolean charging, boolean accessible, long expectedSeconds) {

    private static final Dimensions STANDARD_CAR_LIMIT = new Dimensions(260, 530, 230);

    public VehicleType vehicleType() {
        if (driver.vehicleType() == VehicleType.MOTORCYCLE) {
            return VehicleType.MOTORCYCLE;
        }
        if (size.widthCm() > STANDARD_CAR_LIMIT.widthCm()
                || size.lengthCm() > STANDARD_CAR_LIMIT.lengthCm()
                || size.maxHeightCm() > STANDARD_CAR_LIMIT.maxHeightCm()) {
            return VehicleType.COMMERCIAL;
        }
        return VehicleType.CAR;
    }

    public record Driver(String id, String identityRef, UserType category, boolean identityActive, String plate,
            VehicleType vehicleType, String subscriptionNumber, long validFrom, long validUntil,
            boolean subscriptionActive) {
    }

    public record FlightChoice(long id, String terminalId, boolean departure, long scheduledAt, String number,
            String airline, String remoteAirport) {
    }

}
