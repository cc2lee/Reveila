package com.reveila.server.db;

import org.mindrot.jbcrypt.BCrypt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Lightweight, zero-Hibernate JDBC store for the core Reveila server tables
 * ({@code global_settings}, {@code plugin_registry}, {@code audit_logs}, {@code users}).
 * Shared by both the default Ktor server and the optional Spring Boot shell.
 */
public class JdbcDataStore {

    private static final Logger logger = LoggerFactory.getLogger(JdbcDataStore.class);

    private final DataSource dataSource;

    public JdbcDataStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public boolean isAvailable() {
        if (dataSource == null) {
            return false;
        }
        try (Connection conn = dataSource.getConnection()) {
            return !conn.isClosed();
        } catch (Exception e) {
            return false;
        }
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    public void executeScript(String sql) throws SQLException {
        if (dataSource == null || sql == null || sql.isBlank()) {
            return;
        }
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
    }

    // =========================================================================
    // Global Settings
    // =========================================================================

    public Map<String, String> loadGlobalSettings() {
        Map<String, String> result = new LinkedHashMap<>();
        if (dataSource == null) {
            return result;
        }
        String sql = "SELECT key, value FROM global_settings";
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String k = rs.getString("key");
                String v = rs.getString("value");
                if (k != null && v != null) {
                    result.put(k, v);
                }
            }
        } catch (Exception e) {
            logger.debug("Could not load global_settings (table may not exist yet): {}", e.getMessage());
        }
        return result;
    }

    public void upsertGlobalSetting(String key, String value) {
        if (dataSource == null || key == null) {
            return;
        }
        String updateSql = "UPDATE global_settings SET value = ? WHERE key = ?";
        String insertSql = "INSERT INTO global_settings (key, value) VALUES (?, ?)";
        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement upd = conn.prepareStatement(updateSql)) {
                upd.setString(1, value);
                upd.setString(2, key);
                if (upd.executeUpdate() > 0) {
                    return;
                }
            }
            try (PreparedStatement ins = conn.prepareStatement(insertSql)) {
                ins.setString(1, key);
                ins.setString(2, value);
                ins.executeUpdate();
            }
        } catch (Exception e) {
            logger.warn("Failed to upsert global_setting [{}]: {}", key, e.getMessage());
        }
    }

    // =========================================================================
    // Plugin Registry
    // =========================================================================

    public List<Map<String, Object>> listPlugins() {
        List<Map<String, Object>> list = new ArrayList<>();
        if (dataSource == null) {
            return list;
        }
        String sql = "SELECT plugin_id, version, status, target_cluster_role FROM plugin_registry";
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("pluginId", rs.getString("plugin_id"));
                row.put("version", rs.getString("version"));
                row.put("status", rs.getString("status"));
                row.put("targetClusterRole", rs.getString("target_cluster_role"));
                list.add(row);
            }
        } catch (Exception e) {
            logger.debug("Could not query plugin_registry: {}", e.getMessage());
        }
        return list;
    }

    public void upsertPlugin(String pluginId, String version, String status, String targetClusterRole) {
        if (dataSource == null || pluginId == null) {
            return;
        }
        String updateSql = "UPDATE plugin_registry SET version = ?, status = ?, target_cluster_role = ? WHERE plugin_id = ?";
        String insertSql = "INSERT INTO plugin_registry (plugin_id, version, status, target_cluster_role) VALUES (?, ?, ?, ?)";
        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement upd = conn.prepareStatement(updateSql)) {
                upd.setString(1, version);
                upd.setString(2, status != null ? status : "ACTIVE");
                upd.setString(3, targetClusterRole);
                upd.setString(4, pluginId);
                if (upd.executeUpdate() > 0) {
                    return;
                }
            }
            try (PreparedStatement ins = conn.prepareStatement(insertSql)) {
                ins.setString(1, pluginId);
                ins.setString(2, version);
                ins.setString(3, status != null ? status : "ACTIVE");
                ins.setString(4, targetClusterRole);
                ins.executeUpdate();
            }
        } catch (Exception e) {
            logger.warn("Failed to upsert plugin_registry [{}]: {}", pluginId, e.getMessage());
        }
    }

    public void deletePlugin(String pluginId) {
        if (dataSource == null || pluginId == null) {
            return;
        }
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM plugin_registry WHERE plugin_id = ?")) {
            ps.setString(1, pluginId);
            ps.executeUpdate();
        } catch (Exception e) {
            logger.debug("Failed to delete plugin [{}]: {}", pluginId, e.getMessage());
        }
    }

    // =========================================================================
    // Audit Logs
    // =========================================================================

    public Map<String, Object> saveAuditLog(Map<String, Object> log) {
        Map<String, Object> saved = new LinkedHashMap<>(log);
        UUID id = saved.get("id") != null ? UUID.fromString(String.valueOf(saved.get("id"))) : UUID.randomUUID();
        UUID sessionId = saved.get("sessionId") != null
                ? UUID.fromString(String.valueOf(saved.get("sessionId")))
                : UUID.randomUUID();
        Instant ts = saved.get("timestamp") instanceof Instant inst ? inst : Instant.now();

        saved.put("id", id.toString());
        saved.put("sessionId", sessionId.toString());
        saved.put("timestamp", ts.toString());

        if (dataSource == null) {
            return saved;
        }

        String sql = "INSERT INTO audit_logs (id, session_id, trace_id, target_name, action, proposed_action, " +
                "inner_monologue, reasoning_trace, risk_score, status, policy_triggered, metadata, timestamp) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, id);
            ps.setObject(2, sessionId);
            ps.setString(3, str(saved.get("traceId")));
            ps.setString(4, str(saved.get("targetName")));
            ps.setString(5, str(saved.get("action")));
            ps.setString(6, str(saved.get("proposedAction")));
            ps.setString(7, str(saved.get("innerMonologue")));
            ps.setString(8, str(saved.get("reasoningTrace")));
            Object risk = saved.get("riskScore");
            ps.setBigDecimal(9, risk != null ? new BigDecimal(String.valueOf(risk)) : null);
            ps.setString(10, str(saved.get("status")));
            ps.setString(11, str(saved.get("policyTriggered")));
            ps.setString(12, str(saved.get("metadata")));
            ps.setTimestamp(13, Timestamp.from(ts));
            ps.executeUpdate();
        } catch (Exception e) {
            logger.warn("AuditLog JDBC insert skipped/failed: {}", e.getMessage());
        }
        return saved;
    }

    // =========================================================================
    // Local User Authentication (for Ktor / Spring-free mode)
    // =========================================================================

    public record AuthenticatedUser(String username, List<String> roles, String tenantId) {
    }

    public Optional<AuthenticatedUser> authenticateLocalUser(String username, String rawPassword) {
        if (dataSource == null || username == null || rawPassword == null) {
            return Optional.empty();
        }
        String sql = "SELECT username, password, roles, enabled, org_id FROM users WHERE username = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                boolean enabled = rs.getBoolean("enabled");
                String hash = rs.getString("password");
                if (!enabled || hash == null || hash.isBlank()) {
                    return Optional.empty();
                }
                if (BCrypt.checkpw(rawPassword, hash)) {
                    String rolesRaw = rs.getString("roles");
                    List<String> roles = new ArrayList<>();
                    if (rolesRaw != null && !rolesRaw.isBlank()) {
                        for (String r : rolesRaw.split(",")) {
                            if (!r.isBlank()) {
                                roles.add(r.trim());
                            }
                        }
                    }
                    if (roles.isEmpty()) {
                        roles.add("ROLE_USER");
                    }
                    Object orgId = rs.getObject("org_id");
                    return Optional.of(new AuthenticatedUser(
                            rs.getString("username"),
                            roles,
                            orgId != null ? orgId.toString() : null
                    ));
                }
            }
        } catch (Exception e) {
            logger.debug("Local JDBC user lookup unavailable: {}", e.getMessage());
        }
        return Optional.empty();
    }

    private static String str(Object o) {
        return o != null ? String.valueOf(o) : null;
    }
}
