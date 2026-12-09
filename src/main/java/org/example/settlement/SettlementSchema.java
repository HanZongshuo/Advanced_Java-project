/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;

public final class SettlementSchema {
    private SettlementSchema() { }
    public static void initialize(Connection connection) throws SQLException, IOException {
        if (!connection.getAutoCommit()) throw new SQLException("Initialize settlement tables before starting transactions");
        try (var input = SettlementSchema.class.getResourceAsStream("/settlement-schema.sql")) {
            if (input == null) throw new IOException("Missing settlement-schema.sql");
            try (var statement = connection.createStatement()) {
                for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";"))
                    if (!sql.isBlank()) statement.execute(sql);
            }
        }
        SettlementAudit.backfill(connection);
    }
}
