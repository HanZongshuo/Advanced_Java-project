/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.*;

public final class SecuritySchema {
    private SecuritySchema() { }
    public static boolean enabled() { return Boolean.parseBoolean(System.getProperty("parking.localSecurityOperations", "true")); }
    public static void initialize(Connection c) throws SQLException, IOException {
        if (!c.getAutoCommit()) throw new SQLException("Initialize security tables before starting transactions");
        try (var input = SecuritySchema.class.getResourceAsStream("/security-operations-schema.sql"); var q = c.createStatement()) {
            if (input == null) throw new IOException("Missing security-operations-schema.sql");
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) q.execute(sql);
        }
    }
}
