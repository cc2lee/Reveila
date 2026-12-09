package com.reveila.server.runtime;

import com.reveila.ai.AgentSessionManager;
import com.reveila.server.api.ServerApiHandlers;
import com.reveila.server.cluster.ClusterBridgeService;
import com.reveila.server.db.JdbcDataStore;
import com.reveila.server.db.ServerDataSourceFactory;
import com.reveila.server.model.ServerLocalModelManager;
import com.reveila.server.vector.PgVectorStore;
import com.reveila.system.Properties;
import com.reveila.system.Reveila;
import com.reveila.system.RuntimeUtil;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;

/**
 * Unified, Spring-free lifecycle container for the Reveila server runtime.
 * Used directly by the default Ktor host ({@code :server:ktor}) and can also
 * be wrapped by the optional Enterprise Spring Boot shell ({@code :spring:core}).
 */
public class ReveilaServerRuntime implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(ReveilaServerRuntime.class);

    private final Reveila reveila;
    private final DataSource dataSource;
    private final JdbcDataStore dataStore;
    private final ServerPlatformAdapter platformAdapter;
    private final AgentSessionManager sessionManager;
    private final ServerLocalModelManager localModelManager;
    private final PgVectorStore pgVectorStore;
    private final ClusterBridgeService clusterBridgeService;
    private final OversightTokenAuthority oversightAuthority;
    private final ServerApiHandlers apiHandlers;

    private ReveilaServerRuntime(
            Reveila reveila,
            DataSource dataSource,
            JdbcDataStore dataStore,
            ServerPlatformAdapter platformAdapter,
            AgentSessionManager sessionManager,
            ServerLocalModelManager localModelManager,
            PgVectorStore pgVectorStore,
            ClusterBridgeService clusterBridgeService,
            OversightTokenAuthority oversightAuthority
    ) {
        this.reveila = reveila;
        this.dataSource = dataSource;
        this.dataStore = dataStore;
        this.platformAdapter = platformAdapter;
        this.sessionManager = sessionManager;
        this.localModelManager = localModelManager;
        this.pgVectorStore = pgVectorStore;
        this.clusterBridgeService = clusterBridgeService;
        this.oversightAuthority = oversightAuthority;
        this.apiHandlers = new ServerApiHandlers(reveila, dataStore, localModelManager, oversightAuthority);
    }

    public static ReveilaServerRuntime start(String[] args) throws Exception {
        Properties cmdProps = RuntimeUtil.getArgsAsProperties(args != null ? args : new String[0]);
        DataSource ds = ServerDataSourceFactory.createIfAvailable(cmdProps);
        JdbcDataStore dataStore = new JdbcDataStore(ds);

        Reveila reveila = new Reveila();
        ServerPlatformAdapter adapter = new ServerPlatformAdapter(dataStore, cmdProps);
        reveila.start(adapter);

        AgentSessionManager sessionManager = new AgentSessionManager();
        ServerLocalModelManager localModelManager = new ServerLocalModelManager(reveila);
        PgVectorStore pgVectorStore = new PgVectorStore(ds);
        ClusterBridgeService clusterBridge = new ClusterBridgeService(ds, reveila);
        clusterBridge.start();
        OversightTokenAuthority oversightAuthority = new OversightTokenAuthority();

        logger.info("ReveilaServerRuntime started (version={}, dbAvailable={}, pgVector={}).",
                reveila.getVersion(), adapter.isDatabaseAvailable(), pgVectorStore.isPgVectorAvailable());

        return new ReveilaServerRuntime(
                reveila,
                ds,
                dataStore,
                adapter,
                sessionManager,
                localModelManager,
                pgVectorStore,
                clusterBridge,
                oversightAuthority
        );
    }

    public Reveila getReveila() { return reveila; }
    public DataSource getDataSource() { return dataSource; }
    public JdbcDataStore getDataStore() { return dataStore; }
    public ServerPlatformAdapter getPlatformAdapter() { return platformAdapter; }
    public AgentSessionManager getSessionManager() { return sessionManager; }
    public ServerLocalModelManager getLocalModelManager() { return localModelManager; }
    public PgVectorStore getPgVectorStore() { return pgVectorStore; }
    public ClusterBridgeService getClusterBridgeService() { return clusterBridgeService; }
    public OversightTokenAuthority getOversightAuthority() { return oversightAuthority; }
    public ServerApiHandlers getApiHandlers() { return apiHandlers; }

    @Override
    public void close() {
        try { clusterBridgeService.close(); } catch (Exception ignored) {}
        try { localModelManager.close(); } catch (Exception ignored) {}
        try { reveila.shutdown(); } catch (Exception ignored) {}
        if (dataSource instanceof HikariDataSource hikari) {
            try { hikari.close(); } catch (Exception ignored) {}
        }
    }
}
