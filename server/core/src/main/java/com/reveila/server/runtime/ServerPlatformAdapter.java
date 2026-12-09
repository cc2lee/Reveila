package com.reveila.server.runtime;

import com.reveila.crypto.Cryptographer;
import com.reveila.data.Entity;
import com.reveila.data.JsonFileRepository;
import com.reveila.data.Repository;
import com.reveila.server.db.JdbcDataStore;
import com.reveila.system.BasePlatformAdapter;
import com.reveila.system.Constants;
import com.reveila.system.Properties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Pure-JVM {@link BasePlatformAdapter} backed by {@link JdbcDataStore} (HikariCP)
 * with graceful JSON flat-file fallback and zero Spring dependencies.
 */
public class ServerPlatformAdapter extends BasePlatformAdapter {

    private final JdbcDataStore dataStore;
    private final boolean databaseAvailable;

    public ServerPlatformAdapter(JdbcDataStore dataStore, Properties commandLineArgs) throws Exception {
        super(commandLineArgs);
        this.dataStore = dataStore;
        this.databaseAvailable = dataStore != null && dataStore.isAvailable();
        initialize();
    }

    private void initialize() throws Exception {
        if (databaseAvailable) {
            if ("true".equalsIgnoreCase(getProperties().getProperty(Constants.DB_CREATE_SCHEMA))) {
                executeSqlScript("bin/sql/schema.sql");
            }
            syncGlobalSettingsFromDb();
        } else {
            logger.info("Reveila Server: Database unavailable/disabled; using JSON file storage in "
                    + getSystemHome().resolve("data"));
            setupJsonFallbacks();
        }
    }

    private void executeSqlScript(String relativePath) throws Exception {
        Path scriptPath = getSystemHome().resolve(relativePath);
        if (!Files.exists(scriptPath)) {
            return;
        }
        String content = Files.readString(scriptPath, StandardCharsets.UTF_8);
        if (content != null && !content.isBlank()) {
            dataStore.executeScript(content);
            logger.info("Reveila SQL Executor: Successfully applied " + relativePath);
        }
    }

    @SuppressWarnings("unchecked")
    private void setupJsonFallbacks() {
        try {
            Path dataDir = getSystemHome().resolve("data");
            Repository<Entity, Map<String, Map<String, Object>>> repository =
                    (Repository<Entity, Map<String, Map<String, Object>>>) (Object)
                            new JsonFileRepository(dataDir.toString(), "AuditLog");
            registerRepository("auditlog", repository);
        } catch (Exception e) {
            logger.warning("Failed to setup AuditLog JSON fallback: " + e.getMessage());
        }
    }

    @Override
    public void loadProperties(Properties overrides) throws IOException {
        super.loadProperties(overrides);
        syncGlobalSettingsFromDb();
    }

    private void syncGlobalSettingsFromDb() {
        if (!databaseAvailable || dataStore == null) {
            return;
        }
        Map<String, String> rows = dataStore.loadGlobalSettings();
        rows.forEach((k, v) -> getProperties().setProperty(k, v));
    }

    public boolean isDatabaseAvailable() {
        return databaseAvailable;
    }

    @Override
    public Cryptographer getCryptographer() {
        return null;
    }
}
