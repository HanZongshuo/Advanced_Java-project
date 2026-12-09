/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class LaneClosures {
    private LaneClosures() { }

    public static Map<String, Long> active(Connection connection, long runId, long time) throws SQLException {
        var closures = new HashMap<String, Long>();
        try (var query = connection.prepareStatement("""
                SELECT lane_id, reopens_at FROM parking_simulation.sim_lane_closure
                WHERE run_id = ? AND closed_at <= ? AND reopens_at > ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, time);
            query.setLong(3, time);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    closures.put(rows.getString(1), rows.getLong(2));
                }
            }
        } catch (SQLException error) {
            if ("42S02".equals(error.getSQLState())) return Map.of();
            throw error;
        }
        return Map.copyOf(closures);
    }

    static Set<String> closedAt(Map<String, Long> closures, long time) {
        return closures.entrySet().stream().filter(entry -> entry.getValue() > time)
                .map(Map.Entry::getKey).collect(Collectors.toUnmodifiableSet());
    }

    static void close(Connection connection, long runId, String lane, long now, long reopens) throws SQLException {
        if (reopens <= now) throw new IllegalArgumentException("Reopening must be after the current virtual time");
        Long started = null;
        try (var query = connection.prepareStatement("""
                SELECT closed_at FROM parking_simulation.sim_lane_closure
                WHERE run_id = ? AND lane_id = ? AND closed_at <= ? AND reopens_at > ?
                """)) {
            query.setLong(1, runId);
            query.setString(2, lane);
            query.setLong(3, now);
            query.setLong(4, now);
            try (var rows = query.executeQuery()) {
                if (rows.next()) started = rows.getLong(1);
            }
        }
        try (var write = connection.prepareStatement("""
                INSERT INTO parking_simulation.sim_lane_closure (run_id, lane_id, closed_at, reopens_at)
                VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE reopens_at = ?
                """)) {
            write.setLong(1, runId);
            write.setString(2, lane);
            write.setLong(3, started == null ? now : started);
            write.setLong(4, reopens);
            write.setLong(5, reopens);
            write.executeUpdate();
        }
    }

    static Long nextReopening(Connection connection, long runId, long now) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT MIN(reopens_at) FROM parking_simulation.sim_lane_closure WHERE run_id = ? AND reopens_at > ?
                """)) {
            query.setLong(1, runId);
            query.setLong(2, now);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getObject(1, Long.class) : null;
            }
        }
    }
}
