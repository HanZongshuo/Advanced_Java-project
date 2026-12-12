/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import org.example.device.EntryGate;
import org.example.model.AirportConfiguration;
import org.example.model.AllocationRequest;
import org.example.model.EntryRequest;
import org.example.model.AllocationRequest.Driver;
import org.example.model.AllocationRequest.FlightChoice;

public final class EntryRequestResolver {
    private final AirportConfiguration airport;
    private final org.example.application.port.ParkingStore.Factory stores;

    public EntryRequestResolver(AirportConfiguration airport, org.example.application.port.ParkingStore.Factory stores) {
        this.airport = java.util.Objects.requireNonNull(airport);
        this.stores = java.util.Objects.requireNonNull(stores);
    }

    public AllocationRequest resolve(Connection connection, long runId, long at, EntryGate.Reading reading, AllocationRequest planned)
            throws SQLException {
        EntryRequest input = reading.request();
        Driver driver = stores.open(connection).driver(runId, input.vehicle().licensePlate());
        if (driver == null) throw new IllegalArgumentException("UNKNOWN_PLATE");
        var flight = destination(connection, runId, at, input, planned.flight());
        boolean valid = driver.identityActive() && driver.subscriptionActive()
                && driver.validFrom() <= at && at < driver.validUntil()
                && (input.subscriptionNumber() == null || input.subscriptionNumber().equals(driver.subscriptionNumber()));
        long duration = input.expectedStay() == null ? 3600 : Math.max(1, input.expectedStay().getSeconds());
        return new AllocationRequest(driver, reading.dimensions(), flight, valid, reading.electric(), input.chargingRequired(),
                input.accessibleSpotRequired(), duration);
    }

    private FlightChoice destination(Connection connection, long runId, long at, EntryRequest input,
            FlightChoice planned) throws SQLException {
        if (present(input.departureFlightNumber())) {
            return findDestination(connection, runId, at, input.departureFlightNumber(), "DEPARTURE");
        }
        if (present(input.arrivalFlightNumber())) {
            return findDestination(connection, runId, at, input.arrivalFlightNumber(), "ARRIVAL");
        }
        if (present(input.terminalId())) {
            String terminal = input.terminalId().strip().toUpperCase(Locale.ROOT);
            if (!airport.terminals().containsKey(terminal)) throw new IllegalArgumentException("UNKNOWN_TERMINAL");
            // Retain the plan's flight reference for older schemas. The recorded gate input has no flight.
            return new FlightChoice(planned.id(), terminal, false, at, null, null, null);
        }
        return findDestination(connection, runId, at, input.airlineCode(), null);
    }

    private FlightChoice findDestination(Connection c,long run,long at,String value,String direction) throws SQLException {
        var result=stores.open(c).destination(run,at,value,direction);
        if(result==null) throw new IllegalArgumentException(direction==null ? "NO_AIRLINE_FLIGHT" : "UNKNOWN_FLIGHT");
        return result;
    }
    private static boolean present(String value) { return value!=null && !value.isBlank(); }
}
