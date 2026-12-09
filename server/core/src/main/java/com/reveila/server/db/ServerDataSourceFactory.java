package com.reveila.server.db;

import com.reveila.system.Properties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * Creates a lightweight HikariCP {@link DataSource} from Reveila properties/environment
 * with zero Spring or Hibernate dependencies. Returns {@code null} gracefully when
 * PostgreSQL/JDBC is disabled or unreachable so Reveila continues in zero-DB mode.
 */
public final class ServerDataSourceFactory {

    private static final Logger logger = LoggerFactory.getLogger(ServerDataSourceFactory.class);

    private ServerDataSourceFactory() {
    }

    public static DataSource createIfAvailable(Properties props) {
        String dbEnabled = resolve(props, "reveila.db.enabled", "REVEILA_DB_ENABLED", "true");
        if ("false".equalsIgnoreCase(dbEnabled)) {
            logger.info("Reveila DB disabled via reveila.db.enabled=false. Running in zero-DB mode.");
            return null;
        }

        String jdbcUrl = resolve(props, "reveila.db.url", "REVEILA_DB_URL", null);
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            String host = resolve(props, "REVEILA_DB_HOST", "REVEILA_DB_HOST", "localhost");
            String port = resolve(props, "REVEILA_DB_PORT", "REVEILA_DB_PORT", "5432");
            String dbName = resolve(props, "REVEILA_DB_NAME", "REVEILA_DB_NAME", "reveila_db");
            jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + dbName;
        }

        String username = resolve(props, "REVEILA_DB_USER", "REVEILA_DB_USERNAME", "admin");
        String password = resolve(props, "REVEILA_DB_PASSWORD", "REVEILA_DB_PASSWORD", "");

        try {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(jdbcUrl);
            config.setUsername(username);
            config.setPassword(password);
            config.setPoolName("reveila-hikari-pool");
            config.setMaximumPoolSize(10);
            config.setMinimumIdle(1);
            config.setConnectionTimeout(3000);
            config.setInitializationFailTimeout(3000);

            HikariDataSource ds = new HikariDataSource(config);
            try (Connection conn = ds.getConnection()) {
                if (!conn.isClosed()) {
                    logger.info("Reveila HikariCP DataSource connected: {}", jdbcUrl);
                    return ds;
                }
            }
            ds.close();
        } catch (Exception e) {
            logger.warn("Reveila database unavailable ({}). Continuing in zero-DB / JSON fallback mode.", e.getMessage());
        }
        return null;
    }

    private static String resolve(Properties props, String propKey, String envKey, String defaultVal) {
        if (props != null) {
            String val = props.getProperty(propKey);
            if (val != null && !val.isBlank() && !val.startsWith("${")) {
                return val.trim();
            }
        }
        String sysProp = System.getProperty(propKey);
        if (sysProp != null && !sysProp.isBlank()) {
            return sysProp.trim();
        }
        if (envKey != null) {
            String envVal = System.getenv(envKey);
            if (envVal != null && !envVal.isBlank()) {
                return envVal.trim();
            }
        }
        return defaultVal;
    }
}
