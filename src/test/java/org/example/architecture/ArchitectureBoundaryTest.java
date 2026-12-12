/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.architecture;

import java.io.DataInputStream;
import java.util.ArrayList;
import java.util.List;
import org.example.maintenance.MaintenanceService;
import org.example.settlement.SettlementService;

/** Checks compiled dependencies, including fully qualified names that import-only checks miss. */
public final class ArchitectureBoundaryTest {
    public static void main(String[] args) throws Exception {
        String[] application = {"EntryRequestResolver", "MaintenanceReroutingService", "ParkingEntryService", "ParkingLifecycleService",
                "ParkingEnforcementService", "SpotAllocator", "ZoneOccupancyAlerts", "port/ParkingStore"};
        int checked = 0;
        for (String name : application) {
            for (String constant : utf8("org/example/application/" + name)) {
                if (constant.contains("org/example/simulation/") || constant.contains("org/example/persistence/")
                        || constant.contains("javafx/") || constant.contains("java/sql/PreparedStatement") || constant.contains("java/sql/Statement")
                        || constant.equals("prepareStatement") || constant.equals("createStatement")
                        || constant.contains("java/sql/ResultSet") || constant.contains("java/sql/DriverManager")
                        || constant.contains("parking_simulation.") || constant.contains("mia_parking_spot"))
                    throw new AssertionError(name + " depends on an implementation: " + constant);
            }
            checked++;
        }
        for (String name : List.of("org/example/settlement/PaymentGateway", "org/example/settlement/PaymentGateway$Request",
                "org/example/maintenance/DeviceGateway", "org/example/maintenance/DeviceGateway$Request",
                "org/example/settlement/AutomaticPolicy", "org/example/settlement/AutomaticPaymentProvider", "org/example/settlement/AutomaticSettlement",
                "org/example/settlement/SettlementService", "org/example/maintenance/MaintenanceService")) {
            for (String constant : utf8(name)) if (constant.contains("org/example/simulation/") || constant.contains("Settlement$Simulation")
                    || constant.contains("DeviceGateway$Simulation")) throw new AssertionError("Simulation leaked into " + name);
            checked++;
        }
        for (Class<?> service : List.of(SettlementService.class, MaintenanceService.class)) {
            for (var method : service.getDeclaredMethods()) for (var parameter : method.getParameterTypes())
                if (parameter.getName().contains("Outcome") || parameter.getName().contains("Simulation"))
                    throw new AssertionError("Demo input leaked into " + method);
        }
        System.out.println("PASS compiled architecture boundaries: " + checked + " classes and business method signatures");
    }

    private static List<String> utf8(String name) throws Exception {
        try (var input = new DataInputStream(ArchitectureBoundaryTest.class.getResourceAsStream("/" + name + ".class"))) {
            if (input.readInt() != 0xCAFEBABE) throw new AssertionError("Invalid class file");
            input.readUnsignedShort(); input.readUnsignedShort(); int count = input.readUnsignedShort();
            var strings = new ArrayList<String>();
            for (int i = 1; i < count; i++) {
                switch (input.readUnsignedByte()) {
                    case 1 -> strings.add(input.readUTF());
                    case 3, 4 -> input.skipNBytes(4);
                    case 5, 6 -> { input.skipNBytes(8); i++; }
                    case 7, 8, 16, 19, 20 -> input.skipNBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> input.skipNBytes(4);
                    case 15 -> input.skipNBytes(3);
                    default -> throw new AssertionError("Unknown constant pool entry");
                }
            }
            return strings;
        }
    }
}
