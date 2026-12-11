/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.billing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;

/** Runs before simulation transactions: MySQL DDL must not implicitly commit a parking event. */
public final class BillingSchema {
    private BillingSchema() { }
    public static void initialize(Connection connection) throws IOException, SQLException {
        if (!connection.getAutoCommit()) throw new SQLException("Initialize billing schema before event transactions");
        try (var input = BillingSchema.class.getResourceAsStream("/billing-schema.sql")) {
            if (input == null) throw new IOException("Missing billing-schema.sql");
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            try (var statement = connection.createStatement()) {
                for (String command : sql.split(";")) if (!command.isBlank()) statement.execute(command);
            }
        }
    }
}
