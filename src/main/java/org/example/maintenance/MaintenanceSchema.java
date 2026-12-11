/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.maintenance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.*;

public final class MaintenanceSchema {
    private MaintenanceSchema() { }
    public static boolean enabled() { return Boolean.parseBoolean(System.getProperty("parking.localMaintenance", "true")); }
    public static void initialize(Connection c) throws SQLException, IOException {
        if (!c.getAutoCommit()) throw new SQLException("Initialize maintenance tables before starting transactions");
        try (var input = MaintenanceSchema.class.getResourceAsStream("/maintenance-schema.sql"); var q = c.createStatement()) {
            if (input == null) throw new IOException("Missing maintenance-schema.sql");
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) q.execute(sql);
        }
    }
    public static boolean exists(Connection c) throws SQLException {
        try (var q = c.prepareStatement("SELECT 1 FROM information_schema.tables WHERE table_schema='parking_simulation' AND table_name='maintenance_bay'"); var r = q.executeQuery()) { return r.next(); }
    }
}
