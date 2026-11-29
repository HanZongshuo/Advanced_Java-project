package org.example.local;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;

/** Local deployment helper, outside the application's source tree. Uses the dedicated .local server only. */
public final class LocalDatabaseSetup {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Expected mode, project root and port");
        String mode = args[0]; Path root = Paths.get(args[1]).toAbsolutePath(); int port = Integer.parseInt(args[2]);
        String password = required("PARKING_LOCAL_ADMIN_PASSWORD");
        String url = "jdbc:mysql://127.0.0.1:" + port + "/?serverTimezone=UTC&connectTimeout=3000";
        Connection connection;
        boolean firstInitialization = false;
        try { connection = DriverManager.getConnection(url, "root", password); }
        catch (SQLException error) {
            if (!mode.equals("initialize") || error.getErrorCode() != 1045) throw error;
            connection = DriverManager.getConnection(url, "root", ""); firstInitialization = true;
        }
        try (Connection owned = connection) {
            try (Statement query = owned.createStatement(); ResultSet rows = query.executeQuery("SELECT @@datadir")) {
                rows.next();
                if (!Paths.get(rows.getString(1)).toRealPath().equals(root.resolve(".local/mysql/data").toRealPath()))
                    throw new IllegalStateException("Connection is not the dedicated project database");
            }
            if (mode.equals("shutdown")) {
                try (Statement statement = owned.createStatement()) { statement.execute("SHUTDOWN"); }
                return;
            }
            if (mode.equals("initialize")) {
                String appPassword = required("PARKING_LOCAL_APP_PASSWORD");
                if (firstInitialization) execute(owned, "ALTER USER 'root'@'localhost' IDENTIFIED BY " + literal(password));
                execute(owned, "CREATE DATABASE IF NOT EXISTS harbor_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
                execute(owned, "CREATE DATABASE IF NOT EXISTS parking_simulation CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
                script(owned, root.resolve("src/main/resources/parking-users.sql"));
                script(owned, root.resolve("src/main/resources/parking-flights.sql"));
                execute(owned, "CREATE USER IF NOT EXISTS 'mia_local'@'127.0.0.1' IDENTIFIED BY " + literal(appPassword));
                execute(owned, "ALTER USER 'mia_local'@'127.0.0.1' IDENTIFIED BY " + literal(appPassword));
                for (String database : new String[] { "harbor_parking", "parking_simulation" })
                    execute(owned, "GRANT SELECT,INSERT,UPDATE,CREATE,REFERENCES ON " + database + ".* TO 'mia_local'@'127.0.0.1'");
                for (String database : new String[] { "parking_users", "parking_flights" })
                    execute(owned, "GRANT SELECT ON " + database + ".* TO 'mia_local'@'127.0.0.1'");
                System.out.println("Local databases and application account initialized.");
            } else if (!mode.equals("status")) throw new IllegalArgumentException("Unknown deployment helper mode");
            for (String table : new String[] { "parking_users.user_profile", "parking_users.registered_vehicle",
                    "parking_users.subscription", "parking_flights.flight_template" }) {
                try (Statement query = owned.createStatement(); ResultSet rows = query.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    rows.next(); System.out.println(table + "=" + rows.getLong(1));
                }
            }
            try (Statement query = owned.createStatement(); ResultSet rows = query.executeQuery("SELECT VERSION()")) {
                rows.next(); System.out.println("MySQL=" + rows.getString(1) + "; port=" + port);
            }
            if (mode.equals("status")) {
                boolean started;
                try (Statement query = owned.createStatement(); ResultSet rows = query.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='parking_simulation' AND table_name='sim_session'")) {
                    rows.next(); started = rows.getInt(1) != 0;
                }
                if (started) {
                    try (Statement query = owned.createStatement(); ResultSet rows = query.executeQuery("SELECT state,COUNT(*) FROM parking_simulation.sim_session GROUP BY state ORDER BY state")) {
                        while (rows.next()) System.out.println("sessions." + rows.getString(1) + "=" + rows.getLong(2));
                    }
                    try (Statement query = owned.createStatement(); ResultSet rows = query.executeQuery("SELECT COUNT(*) FROM parking_simulation.billing_invoice")) {
                        rows.next(); System.out.println("invoices=" + rows.getLong(1));
                    }
                    try (Statement query = owned.createStatement(); ResultSet rows = query.executeQuery("SELECT COUNT(*) FROM parking_simulation.sim_session s LEFT JOIN parking_simulation.billing_invoice i ON i.session_id=s.session_id WHERE s.billable_seconds IS NOT NULL AND i.session_id IS NULL")) {
                        rows.next(); System.out.println("vacated.sessions.without.invoice=" + rows.getLong(1));
                    }
                }
            }
        }
    }
    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) { statement.execute(sql); }
    }
    private static void script(Connection connection, Path file) throws Exception {
        for (String sql : Files.readString(file, StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) execute(connection, sql);
    }
    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing local deployment environment value");
        return value;
    }
    private static String literal(String value) {
        // Generated credentials use only base64 characters plus a fixed strength suffix.
        if (!value.matches("[A-Za-z0-9+/=!]+")) throw new IllegalArgumentException("Invalid generated credential");
        return "'" + value + "'";
    }
}
