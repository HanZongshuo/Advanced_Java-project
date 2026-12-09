package org.example.settlement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;

/** Adds tables only. Original schemas and original Java sources are never changed. */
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
