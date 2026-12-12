/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation.demo;

import java.sql.SQLException;
import org.example.maintenance.DeviceGateway;
import org.example.maintenance.Maintenance.Result;
import org.example.maintenance.MaintenanceService;
import org.example.settlement.SettlementService.Connections;

public final class DemoMaintenanceService extends MaintenanceService {
    private final DeviceGateway configured;
    public DemoMaintenanceService(Connections connections,String airport,DeviceGateway gateway) { super(connections,airport,gateway);configured=gateway; }
    public boolean simulationAvailable() { return configured instanceof SimulatedDeviceGateway; }
    public Result test(String key,String spot,long revision,DeviceGateway.Component component,DeviceOutcome outcome,boolean repair) throws SQLException {
        java.util.Objects.requireNonNull(outcome);
        if(configured instanceof SimulatedDeviceGateway simulator)
            return usingGateway(simulator.withOutcome(outcome)).test(key,spot,revision,component,repair);
        if(outcome!=DeviceOutcome.PASS) throw new IllegalStateException("This device has no demonstration outcome controls");
        return super.test(key,spot,revision,component,repair);
    }
}
