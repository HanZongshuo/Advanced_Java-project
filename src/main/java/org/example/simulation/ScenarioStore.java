/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.example.model.AirportConfiguration;

public final class ScenarioStore {
    private ScenarioStore() { }

    public static ScenarioSettings draft(Connection connection, AirportConfiguration airport)
            throws SQLException, IOException {
        try (var query = connection.prepareStatement("""
                SELECT settings FROM parking_simulation.sim_scenario_draft
                WHERE layout_database=DATABASE() AND airport_id=?
                """)) {
            query.setString(1, airport.airportId());
            try (var rows = query.executeQuery()) {
                if (rows.next()) return ScenarioSettings.decode(rows.getString(1), airport);
            }
        } catch (SQLException error) {
            if (!"42S02".equals(error.getSQLState())) throw error;
        }
        return ScenarioSettings.defaults(airport);
    }

    public static void saveDraft(Connection connection, AirportConfiguration airport, ScenarioSettings settings)
            throws SQLException, IOException {
        SimulationRunner.createSchema(connection);
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_scenario_draft (layout_database, airport_id, settings)
                VALUES (DATABASE(), ?, ?) AS incoming ON DUPLICATE KEY UPDATE settings=incoming.settings
                """)) {
            insert.setString(1, airport.airportId());
            insert.setString(2, settings.encode());
            insert.executeUpdate();
        }
    }

    static ScenarioSettings frozen(Connection connection, AirportConfiguration airport, long runId)
            throws SQLException, IOException {
        try (var query = connection.prepareStatement("""
                SELECT settings FROM parking_simulation.sim_scenario WHERE run_id=?
                """)) {
            query.setLong(1, runId);
            try (var rows = query.executeQuery()) {
                if (rows.next()) return ScenarioSettings.decode(rows.getString(1), airport);
            }
        } catch (SQLException error) {
            if (!"42S02".equals(error.getSQLState())) throw error;
        }
        return null;
    }

    static void freeze(Connection connection, long runId, ScenarioSettings settings) throws SQLException, IOException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_scenario (run_id, settings) VALUES (?, ?)
                """)) {
            insert.setLong(1, runId);
            insert.setString(2, settings.encode());
            insert.executeUpdate();
        }
    }

    public static List<Long> runs(Connection connection, String airportId) throws SQLException {
        var ids = new ArrayList<Long>();
        try (var query = connection.prepareStatement("""
                SELECT run_id FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=?
                ORDER BY run_id DESC
                """)) {
            query.setString(1, airportId);
            try (var rows = query.executeQuery()) {
                while (rows.next()) ids.add(rows.getLong(1));
            }
        } catch (SQLException error) {
            if (!"42S02".equals(error.getSQLState())) throw error;
        }
        return List.copyOf(ids);
    }
}
