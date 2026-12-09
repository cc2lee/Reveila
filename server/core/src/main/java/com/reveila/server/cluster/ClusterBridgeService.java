package com.reveila.server.cluster;

import com.reveila.cluster.ClusterPulse;
import com.reveila.cluster.ClusterService;
import com.reveila.system.Constants;
import com.reveila.system.Reveila;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;

/**
 * Pure-JVM bridge between native Reveila {@link ClusterService} state-synchronization pulses
 * and an optional PostgreSQL NOTIFY/LISTEN Enterprise Data Plane bridge (zero Spring dependencies).
 */
public class ClusterBridgeService implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(ClusterBridgeService.class);

    private final DataSource dataSource;
    private final Reveila reveila;
    private volatile Thread pgListenerThread;

    public ClusterBridgeService(DataSource dataSource, Reveila reveila) {
        this.dataSource = dataSource;
        this.reveila = reveila;
    }

    public void start() {
        ClusterService clusterService = reveila.getClusterService();
        if (clusterService != null) {
            clusterService.addPulseListener(this::handleNativePulse);
            logger.info("[CLUSTER] Attached native ClusterService pulse listener (role={}, nodeId={}).",
                    clusterService.getRole(), clusterService.getNodeId());
        }

        if (shouldStartPostgresBridge()) {
            Thread thread = new Thread(this::listenForPostgresUpdates, "Reveila-PgClusterBridge");
            thread.setDaemon(true);
            this.pgListenerThread = thread;
            thread.start();
        }
    }

    @Override
    public void close() {
        Thread thread = this.pgListenerThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private void handleNativePulse(ClusterPulse pulse) {
        String channel = pulse.getChannel();
        logger.info("[CLUSTER] NATIVE PULSE: {} (v={}, term={}) -> {}",
                channel, pulse.getConfigVersion(), pulse.getTerm(), pulse.getPayload());

        if (Constants.CLUSTER_CHANNEL_CONFIG.equals(channel)) {
            if (reveila.getSystemContext() != null && pulse.getConfigUpdates() != null) {
                pulse.getConfigUpdates().forEach((k, v) ->
                        reveila.getSystemContext().getProperties().setProperty(k, v));
            }
        } else if (Constants.CLUSTER_CHANNEL_VECTOR.equals(channel)) {
            logger.info("[CLUSTER] Vector store synchronized for entity/doc: {}", pulse.getPayload());
        } else if (Constants.CLUSTER_CHANNEL_ROUTING.equals(channel)) {
            logger.info("[CLUSTER] Active routing table updated (routingVersion={}).", pulse.getRoutingVersion());
        }
    }

    private boolean shouldStartPostgresBridge() {
        if (dataSource == null || reveila.getSystemContext() == null) {
            return false;
        }
        String bridgeFlag = reveila.getSystemContext().getProperties()
                .getProperty("cluster.pg.bridge.enabled", "false");
        return "true".equalsIgnoreCase(bridgeFlag);
    }

    private void listenForPostgresUpdates() {
        logger.info("[CLUSTER] Starting optional PostgreSQL NOTIFY/LISTEN bridge...");

        while (!Thread.currentThread().isInterrupted()) {
            try (Connection conn = dataSource.getConnection()) {
                if (!conn.isWrapperFor(org.postgresql.PGConnection.class)) {
                    logger.info("[CLUSTER] Active DataSource is not PostgreSQL; disabling PG bridge.");
                    return;
                }
                org.postgresql.PGConnection pgConn = conn.unwrap(org.postgresql.PGConnection.class);

                try (Statement stmt = conn.createStatement()) {
                    stmt.execute("LISTEN " + Constants.CLUSTER_CHANNEL_CONFIG);
                    stmt.execute("LISTEN " + Constants.CLUSTER_CHANNEL_VECTOR);
                }

                while (!Thread.currentThread().isInterrupted()) {
                    org.postgresql.PGNotification[] notifications = pgConn.getNotifications(10000);
                    if (notifications != null) {
                        for (org.postgresql.PGNotification notification : notifications) {
                            String channel = notification.getName();
                            String payload = notification.getParameter();
                            logger.info("[CLUSTER-PG] RECEIVED PG PULSE: {} -> {}", channel, payload);

                            if (Constants.CLUSTER_CHANNEL_CONFIG.equals(channel)) {
                                reveila.getSystemContext().getPlatformAdapter().loadProperties(null);
                            }

                            ClusterService clusterService = reveila.getClusterService();
                            if (clusterService != null && !clusterService.getStandalone()) {
                                clusterService.publishPulse(channel, payload != null ? payload : "", null);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                logger.warn("[CLUSTER-PG] Connection lost or Error: {}", e.getMessage());
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
