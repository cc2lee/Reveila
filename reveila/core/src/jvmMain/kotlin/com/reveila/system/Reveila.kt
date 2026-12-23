package com.reveila.system

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import com.reveila.system.logging.PlatformLogger
import com.reveila.cluster.ClusterService
import com.reveila.crypto.CryptoException
import com.reveila.crypto.Cryptographer
import com.reveila.crypto.DefaultCryptographer
import com.reveila.error.ConfigurationException
import com.reveila.error.SystemException
import com.reveila.event.EventConsumer
import com.reveila.event.EventManager
import com.reveila.event.EventObject
import com.reveila.util.TimeFormat

/**
 * @author Charles Lee
 */
open class Reveila : AutoCloseable, EventConsumer, ReveilaEngine {

    private var startExecutor: ExecutorService? = null
    private var platformAdapter: PlatformAdapter? = null
    private val properties: Properties = Properties()
    var systemContext: SystemContext? = null
        private set
    private var strictMode: Boolean = true
    private var startedProxies: MutableList<SystemProxy>? = null
    private var logger: PlatformLogger? = null
    private var localUrl: String = "http://localhost/"
    private var standalone: Boolean = true
    private val isRunningFlag: AtomicBoolean = AtomicBoolean(false)
    private val localhostUrlString: String = "http://localhost/"
    private var clusterPluginPulseListener: com.reveila.cluster.ClusterPulseListener? = null

    /**
     * Optional callback invoked on Worker nodes when the Cluster Lead pushes a lightweight
     * [Constants.CLUSTER_CHANNEL_UPDATES] notification (category, version, manifestSha256).
     * Hosts (Desktop/Server) use this to trigger an immediate pull check via the 3-tier download path.
     */
    @Volatile
    var clusterUpdateNotificationListener: ((category: String, version: String, manifestSha256: String) -> Unit)? = null

    override fun isRunning(): Boolean = isRunningFlag.get()

    override fun getVersion(): String {
        val ctxVersion = systemContext?.getSystemVersion()
        if (!ctxVersion.isNullOrBlank()) {
            return ctxVersion
        }
        val propVersion = properties.getProperty(Constants.SYSTEM_VERSION, Constants.DEFAULT_SYSTEM_VERSION)
        return if (propVersion.isNullOrBlank()) Constants.DEFAULT_SYSTEM_VERSION else propVersion.trim()
    }

    override fun close() {
        shutdown()
    }

    @Synchronized
    override fun shutdown() {
        if (!isRunningFlag.get()) {
            return
        }

        isRunningFlag.set(false)
        var error = false

        val startMsg = "Shutting down Reveila..."
        logger?.info(startMsg)

        clusterPluginPulseListener?.let { listener ->
            getClusterService()?.removePulseListener(listener)
        }
        clusterPluginPulseListener = null

        // Stop the executor from taking new tasks
        startExecutor?.shutdownNow()
        error = !stopComponents()

        systemContext?.clear()
        platformAdapter?.unplug()

        if (!error) {
            logger?.info("Reveila shut down successfully.")
        } else {
            logger?.warning("Reveila shut down with errors. Check logs for details.")
        }

        try {
            if (startExecutor?.awaitTermination(5, TimeUnit.SECONDS) == false) {
                logger?.warning("Some start-up threads did not exit cleanly.")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    @Synchronized
    @Throws(Exception::class)
    open fun start() {
        start(DefaultPlatformAdapter())
    }

    @Synchronized
    @Throws(Exception::class)
    open fun start(platformAdapter: PlatformAdapter) {
        this.platformAdapter = platformAdapter
        this.startExecutor = (platformAdapter as? BasePlatformAdapter)?.getExecutor() ?: Executors.newFixedThreadPool(4)
        platformAdapter.getProperties()?.let { this.properties.putAll(it) }
        this.logger = platformAdapter.getLogger()
        val configuredNodeUrl = this.properties.getProperty(Constants.CLUSTER_NODE_URL)?.trim()?.trimEnd('/')
        this.localUrl = if (!configuredNodeUrl.isNullOrBlank()) configuredNodeUrl else localhostUrlString

        printLogo()
        logStartupBanner()
        val beginTime = System.currentTimeMillis()

        try {
            this.standalone = !"false".equals(this.properties.getProperty(Constants.STANDALONE_MODE), ignoreCase = true)
        } catch (e: Exception) {
        }

        createSystemContext(this.properties)
        this.platformAdapter?.plug(this)

        strictMode = !"false".equals(this.properties.getProperty(Constants.LAUNCH_STRICT_MODE), ignoreCase = true)
        var timeoutSeconds = 60L
        try {
            timeoutSeconds = this.properties.getProperty(Constants.COMPONENT_START_TIMEOUT, "60")!!.toLong()
        } catch (e: NumberFormatException) {
            logger?.warning("Invalid value for ${Constants.COMPONENT_START_TIMEOUT}. Using default: 60")
        }

        var platform = properties.getProperty("platform")
        if (platform.isNullOrBlank()) {
            throw ConfigurationException("Platform not specified in ${Constants.SYSTEM_PROPERTIES}.")
        }

        platform = platform.trim().lowercase()

        val componentMap = LinkedHashMap<String, MetaObject>()

        // 1. Discover Shared Components (Tier 1)
        val sharedMetaObjects = parseMetaObjects(Constants.CONFIGS_DIR_NAME + File.separator + "shared")
        for (mObj in sharedMetaObjects) {
            mObj.isPlugin = false
            componentMap[mObj.getName() ?: ""] = mObj
        }

        // 2. Discover Platform-Specific Components (Tier 2 - Overwrites Shared)
        val platformMetaObjects = parseMetaObjects(Constants.CONFIGS_DIR_NAME + File.separator + platform)
        for (mObj in platformMetaObjects) {
            mObj.isPlugin = false
            componentMap[mObj.getName() ?: ""] = mObj
        }

        val finalComponentList = ArrayList(componentMap.values)

        // 3. Discover Plugins
        val pluginMetaObjects = parseMetaObjects(Constants.CONFIGS_DIR_NAME + File.separator + "plugins")
        for (mObj in pluginMetaObjects) {
            mObj.isPlugin = true
        }

        val allMetaObjects = ArrayList<MetaObject>(finalComponentList)
        allMetaObjects.addAll(pluginMetaObjects)

        // PHASE 2: VALIDATION (Linting & Cycle Detection for ALL components together)
        try {
            ConfigurationLinter().lint(allMetaObjects, this.properties)
            logger?.info("✅ Full Configuration validation complete. No issues found.")
        } catch (e: Exception) {
            handleStartError("Configuration validation failed.", e)
        }

        // PHASE 3: EXECUTION
        val provisioner = createLibraryProvisioner()
        val pluginProvisioner = createPluginProvisioner()
        val activePlugins = ArrayList(pluginMetaObjects)

        // Reconcile any owner-selected plugins declared in `plugin.selected`
        val ownerSelectedIds = PluginProvisioner.parseSelectedPluginIds(this.properties)
        if (ownerSelectedIds.isNotEmpty()) {
            provisionSelectedPlugins(ownerSelectedIds, pluginProvisioner, activePlugins)
        }

        if (!standalone) {
            val bootstrapNames = setOf(Constants.REMOTE_REVEILA, Constants.CLUSTER_SERVICE)
            val bootstrapComponents = sortMetaObjects(finalComponentList.filter { it.getName() in bootstrapNames })
            val remainingComponents = finalComponentList.filter { it.getName() !in bootstrapNames }

            // 3a. Start cluster bootstrap core (remote.reveila -> ClusterService)
            startComponents(Constants.COMPONENT, bootstrapComponents, timeoutSeconds, provisioner, pluginProvisioner)

            val clusterSvc = getClusterService()
            val citizenProfileJson = if (clusterSvc != null && clusterSvc.role == com.reveila.cluster.NodeRole.WORKER && clusterSvc.leaderReachable) {
                clusterSvc.fetchComputeProfileFromLeader()
            } else {
                null
            }

            // Reconcile plugins assigned by the Cluster Lead for this Worker node
            if (clusterSvc != null && clusterSvc.role == com.reveila.cluster.NodeRole.WORKER && clusterSvc.leaderReachable) {
                val leadAssignedIds = clusterSvc.fetchAssignedPluginsFromLeader()
                if (leadAssignedIds.isNotEmpty()) {
                    val clusterPluginProvisioner = createPluginProvisioner(clusterSvc.leaderUrl)
                    provisionSelectedPlugins(leadAssignedIds, clusterPluginProvisioner, activePlugins)
                }
            }

            if (!citizenProfileJson.isNullOrBlank()) {
                logger?.info(
                    "🧩 Citizen node (${clusterSvc?.computePower}) received preset compute profile from Lead Node. " +
                        "Provisioning libraries and starting assigned components..."
                )
                val profileMetaObjects = Configuration(citizenProfileJson).getMetaObjects()
                    .filter { it.getName() !in bootstrapNames }
                val sortedProfile = sortMetaObjects(profileMetaObjects)
                startComponents(Constants.COMPONENT, sortedProfile, timeoutSeconds, provisioner, pluginProvisioner)

                val sortedPlugins = sortMetaObjects(activePlugins)
                startComponents(Constants.PLUGIN, sortedPlugins, timeoutSeconds, provisioner, pluginProvisioner)
                clusterSvc?.refreshLocalServices()
                clusterSvc?.sendHeartbeat()
            } else {
                val sortedRemaining = sortMetaObjects(remainingComponents)
                startComponents(Constants.COMPONENT, sortedRemaining, timeoutSeconds, provisioner, pluginProvisioner)

                val sortedPlugins = sortMetaObjects(activePlugins)
                startComponents(Constants.PLUGIN, sortedPlugins, timeoutSeconds, provisioner, pluginProvisioner)
                clusterSvc?.refreshLocalServices()
            }
        } else {
            // Standalone execution: start all components & plugins in dependency-aware order
            val sortedComponents = sortMetaObjects(finalComponentList)
            startComponents(Constants.COMPONENT, sortedComponents, timeoutSeconds, provisioner, pluginProvisioner)

            val sortedPlugins = sortMetaObjects(activePlugins)
            startComponents(Constants.PLUGIN, sortedPlugins, timeoutSeconds, provisioner, pluginProvisioner)

            getClusterService()?.refreshLocalServices()
        }

        isRunningFlag.set(true)
        if (!standalone) {
            attachClusterPluginPulseListener(getClusterService())
        }
        logStartupCompletion(beginTime)

        logger?.info("${getDisplayName(this.properties)} is running...")
    }

    open fun invokeAsync(
        componentName: String,
        methodName: String,
        params: Array<Any?>?,
        callerIp: String?,
        subject: Subject
    ): CompletableFuture<Any?> {
        return CompletableFuture.supplyAsync {
            try {
                invoke(componentName, methodName, params, callerIp, subject)
            } catch (e: Exception) {
                throw RuntimeException(e)
            }
        }
    }

    @Throws(Exception::class)
    override fun invoke(
        componentName: String,
        methodName: String,
        params: Array<Any?>?,
        callerIp: String?,
        subject: Subject?
    ): Any? {
        val startTime = System.currentTimeMillis()
        val ctx = systemContext
            ?: throw IllegalStateException("SystemContext is not initialized. Cannot invoke component.")
        val effectiveSubject = subject ?: ctx.subject

        if (!callerIp.isNullOrBlank()) {
            logger?.info("Received invocation request from $callerIp for target: $componentName, method: $methodName")
        }

        // 1. Cluster control-plane RPCs and locally hosted components always execute locally
        val isClusterControlCall = componentName == Constants.CLUSTER_SERVICE
        if (isClusterControlCall || ctx.hasProxy(componentName)) {
            return try {
                val proxy = ctx.getProxy(componentName, effectiveSubject)
                val result = proxy.invoke(methodName, params)
                val timeUsed = System.currentTimeMillis() - startTime
                PerformanceTracker.getInstance().track(timeUsed, this.localUrl)
                result
            } catch (e: IllegalArgumentException) {
                throw ConfigurationException("Component '$componentName' not found.", e)
            }
        }

        // 2. Service missing locally in cluster mode -> resolve via ClusterService (local cache -> Lead Node query)
        if (!standalone) {
            val clusterService = getClusterService()
            if (clusterService != null) {
                val targetUrl = clusterService.resolveRemoteNodeUrl(componentName)
                if (!targetUrl.isNullOrBlank() && targetUrl != this.localUrl) {
                    return invokeOnClusterNode(
                        clusterService = clusterService,
                        targetUrl = targetUrl,
                        componentName = componentName,
                        methodName = methodName,
                        params = params,
                        startTime = startTime
                    )
                }
            }

            // Legacy fallback when ClusterService is not configured
            val url = PerformanceTracker.getInstance().getBestNodeUrl()
            if (url != null && url != this.localUrl) {
                try {
                    val proxy = ctx.getProxy(Constants.REMOTE_REVEILA, effectiveSubject)
                    val result = proxy.invoke("invoke", arrayOf(url, componentName, methodName, params))
                    val timeUsed = System.currentTimeMillis() - startTime
                    PerformanceTracker.getInstance().track(timeUsed, url)
                    return result
                } catch (e: IllegalArgumentException) {
                    // Ignore, Remote Reveila not configured
                } catch (e: Exception) {
                    PerformanceTracker.getInstance().track(PerformanceTracker.DEFAULT_PENALTY_MS, url)
                    logger?.severe("Remote invocation failed. Error: ${e.message}")
                }
            }
        }

        throw ConfigurationException("Component '$componentName' not found locally or in cluster routing table.")
    }

    open fun getClusterService(): ClusterService? {
        val ctx = systemContext ?: return null
        if (!ctx.hasProxy(Constants.CLUSTER_SERVICE)) return null
        return try {
            ctx.getProxy(Constants.CLUSTER_SERVICE).getInstance() as? ClusterService
        } catch (_: Exception) {
            null
        }
    }

    open fun getRemoteService(): com.reveila.service.RemoteService? {
        val ctx = systemContext ?: return null
        if (!ctx.hasProxy(Constants.REMOTE_REVEILA)) return null
        return try {
            ctx.getProxy(Constants.REMOTE_REVEILA).getInstance() as? com.reveila.service.RemoteService
        } catch (_: Exception) {
            null
        }
    }

    private fun invokeOnClusterNode(
        clusterService: ClusterService,
        targetUrl: String,
        componentName: String,
        methodName: String,
        params: Array<Any?>?,
        startTime: Long
    ): Any? {
        val secret = systemContext?.properties?.getProperty(Constants.CLUSTER_SECRET)?.takeIf { it.isNotBlank() }
        val headers = if (secret != null) mapOf(Constants.CLUSTER_TOKEN_HEADER to secret) else emptyMap()
        val remoteService = getRemoteService() ?: com.reveila.service.RemoteService().apply {
            this.context = systemContext
        }
        val effectiveArgs = params ?: emptyArray()

        return try {
            remoteService.invokeOnNode(targetUrl, componentName, methodName, effectiveArgs, headers)
        } catch (firstError: Exception) {
            clusterService.invalidateRemoteNode(componentName, targetUrl)
            logger?.warning(
                "Cluster invocation of '$componentName.$methodName' on $targetUrl failed (${firstError.message}). " +
                    "Re-querying Lead Node for an alternate route..."
            )
            val retryUrl = clusterService.resolveRemoteNodeUrl(componentName)
            if (!retryUrl.isNullOrBlank() && retryUrl != targetUrl && retryUrl != this.localUrl) {
                return remoteService.invokeOnNode(retryUrl, componentName, methodName, effectiveArgs, headers)
            }
            throw firstError
        }
    }

    @Throws(Exception::class)
    override fun notifyEvent(evtObj: EventObject) {
        systemContext?.notifyEvent(evtObj)
    }

    private fun printLogo() {
        val logoContent = loadLogoContent()
        val version = this.properties.getProperty(Constants.SYSTEM_VERSION)

        logger?.info("\n$logoContent")
        if (!version.isNullOrBlank()) {
            logger?.info("Version: $version")
        }
        logger?.info("\n")
    }

    private fun loadLogoContent(): String {
        try {
            val logoPath = Constants.CONFIGS_DIR_NAME + "/logo.txt"
            val adapter = this.platformAdapter
            if (adapter != null) {
                val content = adapter.readFileString(logoPath)
                if (content.isNotBlank()) {
                    return content
                }
            }
        } catch (e: Exception) {
            // Fall through to classpath
        }

        try {
            javaClass.classLoader.getResourceAsStream("logo.txt")?.use { `is` ->
                val buffer = ByteArrayOutputStream()
                val data = ByteArray(1024)
                var nRead: Int
                while (`is`.read(data, 0, data.size).also { nRead = it } != -1) {
                    buffer.write(data, 0, nRead)
                }
                return buffer.toString(StandardCharsets.UTF_8.name())
            }
        } catch (e: IOException) {
            // Fall through to hardcoded default
        }

        return "REVEILA"
    }

    private fun logStartupBanner() {
        val displayName = getDisplayName(this.properties)
        logger?.info("Starting $displayName...")
    }

    private fun logStartupCompletion(beginTime: Long) {
        val displayName = getDisplayName(this.properties)
        val msecs = System.currentTimeMillis() - beginTime
        logger?.info("$displayName started successfully. Time taken = ${TimeFormat.timestamp(msecs)}")
    }

    private fun getDisplayName(props: Properties): String {
        val displayName = props.getProperty(Constants.SYSTEM_NAME)
        if (!displayName.isNullOrBlank()) {
            return displayName
        }
        return "Reveila"
    }

    @Throws(CryptoException::class, IllegalStateException::class)
    private fun createSystemContext(props: Properties) {
        val eventManager = EventManager()
        val adapter = this.platformAdapter ?: throw IllegalStateException("PlatformAdapter not initialized")
        var encrypter = adapter.getCryptographer()
        val log = this.logger ?: PlatformLogger("reveila")

        if (encrypter == null) {
            val cryptoKey = System.getenv("REVEILA_CRYPTO_KEY")
            if (!cryptoKey.isNullOrBlank()) {
                var saltHex: String? = System.getenv("REVEILA_CRYPTO_SALT")
                if (saltHex.isNullOrBlank()) {
                    saltHex = props.getProperty("auth.master.salt")
                }

                if (saltHex.isNullOrBlank()) {
                    throw IllegalStateException("No Crypto Salt found. Please set REVEILA_CRYPTO_SALT environment variable.")
                }
                encrypter = DefaultCryptographer(cryptoKey, DefaultCryptographer.hexToBytes(saltHex))
            } else {
                throw IllegalStateException("No Cryptographer found. Please set REVEILA_CRYPTO_KEY environment variable.")
            }
        }

        this.systemContext = SystemContext(props, eventManager, log, encrypter, adapter).apply {
            localPluginHotLoader = { pluginId, jarPath, manifestPath ->
                hotLoadLocalPlugin(pluginId, File(jarPath), File(manifestPath))
            }
            localPluginUninstaller = { pluginId ->
                uninstallAndStopPlugin(pluginId)
            }
        }
    }

    @Throws(Exception::class)
    private fun parseMetaObjects(dir: String): List<MetaObject> {
        val adapter = this.platformAdapter ?: return emptyList()
        val fileArray = adapter.listRelativePaths(dir, ".json")
        val fileList = ArrayList<String>()
        if (fileArray.isNotEmpty()) {
            Collections.addAll(fileList, *fileArray)
        }

        val list = ArrayList<MetaObject>()
        for (file in fileList) {
            try {
                val content = adapter.readFileString(file)
                val config = Configuration(content)
                for (mObj in config.getMetaObjects()) {
                    if (mObj.getName().isNullOrBlank()) {
                        throw ConfigurationException("Component name is not set in configuration file: $file")
                    }
                    list.add(mObj)
                }
                logger?.info("Processed configuration file: $file")
            } catch (e: Exception) {
                handleStartError("Failed to parse configuration file: $file", e)
            }
        }

        return list
    }

    @Throws(Exception::class)
    private fun handleStartError(message: String?, t: Throwable) {
        val msg = if (message.isNullOrBlank()) "System startup error!" else message
        if (strictMode) {
            stopComponents()
            throw SystemException(msg, t)
        } else {
            logger?.let { log ->
                val suffix = if (msg.endsWith(".") || msg.endsWith("!") || msg.endsWith("?")) " " else ". "
                log.severe(msg + suffix + "Continuing in non-strict mode: ${t.message}")
            }
        }
    }

    @Throws(Exception::class)
    private fun setupAutoCall(proxy: Proxy, autoRunConf: Map<String, Any?>?, subject: Subject) {
        if (autoRunConf.isNullOrEmpty()) return

        val methodName = autoRunConf[Constants.RUNNABLE_METHOD]?.toString()
        if (methodName.isNullOrBlank()) {
            throw ConfigurationException("Component auto-run configuration property '${Constants.RUNNABLE_METHOD}' is not set.")
        }

        val delayStr = autoRunConf[Constants.RUNNABLE_DELAY]?.toString()
        if (delayStr.isNullOrBlank() || "null" == delayStr) {
            throw ConfigurationException("Component auto-run configuration property '${Constants.RUNNABLE_DELAY}' is not set.")
        }

        val intervalStr = autoRunConf[Constants.RUNNABLE_INTERVAL]?.toString()
        if (intervalStr.isNullOrBlank() || "null" == intervalStr) {
            throw ConfigurationException("Component auto-run configuration property '${Constants.RUNNABLE_INTERVAL}' is not set.")
        }

        val delay = try {
            delayStr.toLong()
        } catch (e: NumberFormatException) {
            throw ConfigurationException("Invalid numeric value for auto-run configuration: ${e.message}")
        }

        val interval = try {
            intervalStr.toLong()
        } catch (e: NumberFormatException) {
            throw ConfigurationException("Invalid numeric value for auto-run configuration: ${e.message}")
        }

        if (interval < 0) {
            throw ConfigurationException("Component auto-call configuration property '${Constants.RUNNABLE_INTERVAL}' cannot be negative.")
        }

        platformAdapter?.registerAutoCall(proxy.getName(), methodName, delay, interval, this, subject)
    }

    private fun createManifest(tag: String, mObj: MetaObject): Manifest {
        val manifest = Manifest()
        manifest.componentType = tag

        val map = mObj.dataMap
        manifest.name = map[Constants.NAME] as? String
        manifest.displayName = map[Constants.DISPLAY_NAME] as? String
        manifest.version = map[Constants.VERSION] as? String
        manifest.description = map[Constants.DESCRIPTION] as? String
        manifest.author = map[Constants.AUTHOR] as? String
        manifest.implementationClass = map[Constants.CLASS] as? String

        val rolesObj = map[Constants.REQUIRED_ROLES]
        if (rolesObj is List<*>) {
            for (rObj in rolesObj) {
                if (rObj is String) {
                    manifest.requiredRoles.add(rObj)
                }
            }
        }

        val methodsObj = map[Constants.METHODS]
        if (methodsObj is List<*>) {
            val parsedMethods = ArrayList<Manifest.ExposedMethod>()
            for (mDescription in methodsObj) {
                if (mDescription is Map<*, *>) {
                    val method = Manifest.ExposedMethod()
                    method.name = mDescription["name"] as? String
                    method.description = mDescription["description"] as? String
                    method.returnType = mDescription["return"] as? String

                    val methodRolesObj = mDescription[Constants.REQUIRED_ROLES]
                    if (methodRolesObj is List<*>) {
                        for (rObj in methodRolesObj) {
                            if (rObj is String) {
                                method.requiredRoles.add(rObj)
                            }
                        }
                    }

                    val paramsObj = mDescription["parameters"]
                    if (paramsObj is List<*>) {
                        for (pObj in paramsObj) {
                            if (pObj is Map<*, *>) {
                                val param = Manifest.Parameter()
                                param.name = pObj["name"] as? String
                                param.description = pObj["description"] as? String
                                param.type = pObj["type"] as? String
                                param.isRequired = java.lang.Boolean.TRUE == pObj["isRequired"]
                                param.isSecret = java.lang.Boolean.TRUE == pObj["isSecret"]
                                method.parameters.add(param)
                            }
                        }
                    }
                    parsedMethods.add(method)
                }
            }
            manifest.exposedMethods.addAll(parsedMethods)
        }
        return manifest
    }

    private fun createLibraryProvisioner(): LibraryProvisioner {
        val sysHome = this.properties.getProperty(Constants.SYSTEM_HOME)?.takeIf { it.isNotBlank() } ?: "."
        val libsDir = File(sysHome, Constants.LIB_DIR_NAME)
        val downloadBaseUrl = this.properties.getProperty(Constants.DOWNLOAD_BASE_URL)?.takeIf { it.isNotBlank() }
        val leaderUrl = getClusterService()?.leaderUrl?.takeIf { it.isNotBlank() }
            ?: this.properties.getProperty(Constants.CLUSTER_LEADER_URL)?.takeIf { it.isNotBlank() }
        return LibraryProvisioner(
            libsDir = libsDir,
            downloadBaseUrl = downloadBaseUrl,
            clusterLeaderUrl = leaderUrl,
            logger = logger
        )
    }

    open fun createPluginProvisioner(overrideLeaderUrl: String? = null): PluginProvisioner {
        val sysHome = this.properties.getProperty(Constants.SYSTEM_HOME)?.takeIf { it.isNotBlank() } ?: "."
        val pluginsDir = PluginProvisioner.resolvePluginsDir(this.properties)
        val downloadBaseUrl = this.properties.getProperty(Constants.DOWNLOAD_BASE_URL)?.takeIf { it.isNotBlank() }
        val leaderUrl = overrideLeaderUrl?.takeIf { it.isNotBlank() }
            ?: getClusterService()?.leaderUrl?.takeIf { it.isNotBlank() }
            ?: this.properties.getProperty(Constants.CLUSTER_LEADER_URL)?.takeIf { it.isNotBlank() }
        return PluginProvisioner(
            systemHomeDir = File(sysHome),
            pluginsDir = pluginsDir,
            downloadBaseUrl = downloadBaseUrl,
            clusterLeaderUrl = leaderUrl,
            logger = logger
        )
    }

    /**
     * Lists plugins published in the configured Community/Enterprise Plugin Pool (or Cluster Lead mirror).
     */
    @JvmOverloads
    open fun listPoolPlugins(forceRefresh: Boolean = false): List<PluginCatalogEntry> {
        return createPluginProvisioner().fetchCatalog(forceRefresh)
    }

    /**
     * Lists plugins currently installed locally under `${plugin.local.dir}`.
     */
    open fun listInstalledPlugins(): List<InstalledPluginRecord> {
        return createPluginProvisioner().listInstalled()
    }

    /**
     * Installs (or updates) a plugin selected by the instance owner from the configured Plugin Pool,
     * verifies SHA-256, enforces `configs/global-perimeter.json`, and hot-starts (or hot-upgrades) it
     * if the engine is running.
     */
    @JvmOverloads
    @Throws(Exception::class)
    open fun installAndStartPlugin(
        pluginId: String,
        force: Boolean = false,
        overrideLeaderUrl: String? = null
    ): PluginInstallResult {
        val pluginProvisioner = createPluginProvisioner(overrideLeaderUrl)
        val result = pluginProvisioner.installPlugin(pluginId, force)
        val manifestFile = result.manifestFile
        if (isRunningFlag.get() && manifestFile != null && manifestFile.exists()) {
            val config = Configuration(manifestFile.readText(Charsets.UTF_8))
            val metaObjects = config.getMetaObjects().onEach { it.isPlugin = true }
            val ctx = systemContext
            val needsReload = result.downloaded || force ||
                metaObjects.any { m -> m.getName()?.let { ctx?.getProxy(it) } == null }
            if (needsReload) {
                for (mObj in metaObjects) {
                    val name = mObj.getName() ?: continue
                    val oldProxy = ctx?.getProxy(name)
                    if (oldProxy is SystemProxy) {
                        try {
                            oldProxy.stop()
                        } catch (e: Exception) {
                            logger?.warning("Failed to stop previous version of plugin [$name] during hot-upgrade: ${e.message}")
                        }
                        ctx.remove(oldProxy)
                        startedProxies?.remove(oldProxy)
                        platformAdapter?.unregisterAutoCall(name)
                    }
                }
                val timeoutSeconds = this.properties.getProperty(Constants.COMPONENT_START_TIMEOUT, "60")
                    ?.toLongOrNull() ?: 60L
                startComponents(Constants.PLUGIN, metaObjects, timeoutSeconds, createLibraryProvisioner(), pluginProvisioner)
                getClusterService()?.refreshLocalServices()
            }
        }
        return result
    }

    private fun attachClusterPluginPulseListener(clusterSvc: ClusterService?) {
        if (clusterSvc == null) return
        val listener = object : com.reveila.cluster.ClusterPulseListener {
            override fun onPulse(pulse: com.reveila.cluster.ClusterPulse) {
                if (!isRunningFlag.get()) return
                if (clusterSvc.role != com.reveila.cluster.NodeRole.WORKER) return
                val exec = startExecutor ?: return
                when (pulse.channel) {
                    Constants.CLUSTER_CHANNEL_PLUGIN -> {
                        exec.execute {
                            reconcileClusterAssignedPlugins(clusterSvc)
                        }
                    }
                    Constants.CLUSTER_CHANNEL_UPDATES -> {
                        exec.execute {
                            handleClusterUpdatePulse(clusterSvc, pulse.payload)
                        }
                    }
                }
            }
        }
        clusterPluginPulseListener = listener
        clusterSvc.addPulseListener(listener)
    }

    private fun handleClusterUpdatePulse(clusterSvc: ClusterService, rawPayload: String) {
        val parsed = try {
            com.reveila.util.json.JsonUtil.parseJsonStringToMap(rawPayload)
        } catch (_: Exception) {
            emptyMap()
        }
        val category = parsed["category"]?.toString()?.trim()?.lowercase().orEmpty().ifBlank { "updates" }
        val version = parsed["version"]?.toString()?.trim().orEmpty()
        val manifestSha = parsed["manifestSha256"]?.toString()?.trim().orEmpty()
        logger?.info("🔔 Received cluster update pulse [category=$category, version=$version] from Lead Node.")
        if (category == "plugins") {
            reconcileClusterAssignedPlugins(clusterSvc)
        }
        try {
            clusterUpdateNotificationListener?.invoke(category, version, manifestSha)
        } catch (e: Exception) {
            logger?.warning("clusterUpdateNotificationListener failed for [$category/$version]: ${e.message}")
        }
    }

    /**
     * Live (zero-restart) Enterprise Cluster reconciliation: fetches plugins assigned by the
     * Cluster Lead for this Worker node and hot-installs or hot-upgrades any missing/newer versions.
     */
    open fun reconcileClusterAssignedPlugins(clusterSvc: ClusterService? = getClusterService()) {
        if (clusterSvc == null || clusterSvc.role != com.reveila.cluster.NodeRole.WORKER) return
        val assignedIds = clusterSvc.fetchAssignedPluginsFromLeader()
        if (assignedIds.isEmpty()) return
        logger?.info("🔄 Received cluster plugin pulse — reconciling ${assignedIds.size} assigned plugin(s) from Lead Node...")
        for (pluginId in assignedIds) {
            try {
                installAndStartPlugin(pluginId, force = false, overrideLeaderUrl = clusterSvc.leaderUrl)
            } catch (e: Exception) {
                logger?.warning("Failed to reconcile Lead-assigned plugin [$pluginId]: ${e.message}")
            }
        }
    }

    /**
     * Hot-loads or hot-upgrades a locally forged plugin JAR + manifest directly into the running
     * Reveila engine without requiring a remote Plugin Pool download or JVM restart.
     * Enforces local {@code global-perimeter.json} via {@link PerimeterEnforcementMerger}, swaps
     * any existing {@link SystemProxy}, refreshes {@code MetadataRegistry}, and updates {@code ClusterService}.
     */
    @Synchronized
    open fun hotLoadLocalPlugin(
        pluginId: String,
        jarFile: File,
        manifestFile: File
    ): Boolean {
        if (!jarFile.exists() || !manifestFile.exists()) {
            logger?.warning("Cannot hot-load forged plugin [$pluginId]: missing JAR or manifest.")
            return false
        }
        val sysHome = File(this.properties.getProperty(Constants.SYSTEM_HOME) ?: ".")
        val pluginsDir = PluginProvisioner.resolvePluginsDir(this.properties)
        val targetPluginDir = File(pluginsDir, pluginId).apply { mkdirs() }
        val targetJar = File(targetPluginDir, "$pluginId.jar")
        if (jarFile.canonicalPath != targetJar.canonicalPath) {
            jarFile.copyTo(targetJar, overwrite = true)
        }

        val configsPluginsDir = File(sysHome, "${Constants.CONFIGS_DIR_NAME}/${Constants.PLUGIN_DIR_NAME}").apply { mkdirs() }
        val targetManifest = File(configsPluginsDir, "$pluginId.json")
        if (manifestFile.canonicalPath != targetManifest.canonicalPath) {
            manifestFile.copyTo(targetManifest, overwrite = true)
        }
        val globalPerimeterFile = File(sysHome, "${Constants.CONFIGS_DIR_NAME}/global-perimeter.json")
        if (globalPerimeterFile.exists()) {
            try {
                PerimeterEnforcementMerger().mergePerimeterSettings(
                    globalPerimeterFile.absolutePath,
                    configsPluginsDir.absolutePath
                )
            } catch (e: Exception) {
                logger?.warning("Perimeter merge warning for forged plugin [$pluginId]: ${e.message}")
            }
        }

        val config = Configuration(targetManifest.readText(Charsets.UTF_8))
        val metaObjects = config.getMetaObjects().onEach { it.isPlugin = true }
        val ctx = systemContext ?: return false

        for (mObj in metaObjects) {
            val name = mObj.getName() ?: continue
            val oldProxy = ctx.getProxy(name)
            if (oldProxy is SystemProxy) {
                try {
                    oldProxy.stop()
                } catch (e: Exception) {
                    logger?.warning("Failed to stop previous version of forged plugin [$name]: ${e.message}")
                }
                ctx.remove(oldProxy)
                startedProxies?.remove(oldProxy)
                platformAdapter?.unregisterAutoCall(name)
            }
        }

        val timeoutSeconds = this.properties.getProperty(Constants.COMPONENT_START_TIMEOUT, "60")
            ?.toLongOrNull() ?: 60L
        startComponents(Constants.PLUGIN, metaObjects, timeoutSeconds, createLibraryProvisioner(), createPluginProvisioner())
        getClusterService()?.refreshLocalServices()

        return true
    }

    /**
     * Stops a running plugin proxy (if loaded) and removes its local JAR and manifest.
     */
    @Synchronized
    open fun uninstallAndStopPlugin(pluginId: String): Boolean {
        val ctx = systemContext
        val existingProxy = ctx?.getProxy(pluginId)
        if (existingProxy is SystemProxy) {
            try {
                existingProxy.stop()
            } catch (e: Exception) {
                logger?.warning("Failed to stop plugin [$pluginId] before uninstall: ${e.message}")
            }
            ctx.remove(existingProxy)
            startedProxies?.remove(existingProxy)
            platformAdapter?.unregisterAutoCall(pluginId)
            getClusterService()?.unregisterLocalService(pluginId)
        }
        return createPluginProvisioner().uninstallPlugin(pluginId)
    }

    private fun provisionSelectedPlugins(
        pluginIds: List<String>,
        pluginProvisioner: PluginProvisioner,
        activePlugins: MutableList<MetaObject>
    ) {
        val existingNames = activePlugins.mapNotNull { it.getName()?.lowercase() }.toMutableSet()
        for (pluginId in pluginIds) {
            try {
                val res = pluginProvisioner.installPlugin(pluginId, force = false)
                val manifestFile = res.manifestFile
                if (manifestFile != null && manifestFile.exists()) {
                    val parsed = Configuration(manifestFile.readText(Charsets.UTF_8)).getMetaObjects()
                    for (mObj in parsed) {
                        val name = mObj.getName()?.lowercase() ?: continue
                        if (existingNames.add(name)) {
                            mObj.isPlugin = true
                            activePlugins.add(mObj)
                        }
                    }
                }
            } catch (e: Exception) {
                logger?.warning("Failed to provision selected plugin [$pluginId] from pool: ${e.message}")
            }
        }
    }

    @Throws(Exception::class)
    private fun startComponents(
        tag: String,
        metaObjectList: List<MetaObject>?,
        timeoutSeconds: Long,
        provisioner: LibraryProvisioner? = null,
        pluginProvisioner: PluginProvisioner? = null
    ) {
        if (metaObjectList.isNullOrEmpty()) return

        if (startedProxies == null) {
            startedProxies = ArrayList()
        }

        val executor = startExecutor ?: throw IllegalStateException("Executor not initialized")
        val ctx = systemContext ?: throw IllegalStateException("SystemContext not initialized")

        for (mObj in metaObjectList) {
            val compName = mObj.getName() ?: ""
            val debug = "true".equals(this.properties.getProperty("debug"), ignoreCase = true)
            val track = "true".equals(this.properties.getProperty("track"), ignoreCase = true)
            val manifest = createManifest(tag, mObj)
            val type = manifest.componentType ?: "component"
            val proxy = SystemProxy(mObj, manifest)
            proxy.isDebug = debug
            proxy.isManaged = track
            val subject = Subject()
            subject.principals.add(RolePrincipal(type))

            var parentLoader: ClassLoader = javaClass.classLoader

            // Pre-flight library verification & download from download.base.url before starting component
            if (provisioner != null && mObj.getRequiredLibraries().isNotEmpty()) {
                try {
                    val report = provisioner.ensureLibraries(mObj)
                    val libLoader = provisioner.buildClassLoader(parentLoader, report.resolvedFiles)
                    if (libLoader != null) {
                        parentLoader = libLoader
                        proxy.setClassLoader(libLoader)
                    }
                } catch (e: Exception) {
                    handleStartError("Failed to provision required libraries for $tag [$compName].", e)
                    continue
                }
            }

            if (!Constants.COMPONENT.equals(type, ignoreCase = true)) {
                try {
                    val pluginsRootDir = PluginProvisioner.resolvePluginsDir(this.properties)
                    var pluginFolder = File(pluginsRootDir, compName)
                    if (pluginProvisioner != null) {
                        val ensured = pluginProvisioner.ensurePluginArtifact(mObj)
                        if (ensured != null) {
                            pluginFolder = ensured
                        }
                    }
                    if (pluginFolder.exists() && pluginFolder.isDirectory) {
                        val loader = RuntimeUtil.createPluginClassLoader(pluginFolder.absolutePath, parentLoader)
                        proxy.setClassLoader(loader)
                    }
                } catch (e: Exception) {
                    logger?.warning("Failed to initialize plugin ClassLoader for $compName: ${e.message}")
                }
            }
            ctx.add(proxy)

            try {
                if (!mObj.isAutoStart()) {
                    logger?.info("ℹ️ Skipping auto-start for $tag: $compName")
                    continue
                }

                val autoRunConf = mObj.getAutoRunConf()

                val startFuture = CompletableFuture.runAsync({
                    try {
                        proxy.start()
                        setupAutoCall(proxy, autoRunConf, subject)
                    } catch (e: Exception) {
                        throw RuntimeException(e)
                    }
                }, executor)

                startFuture.get(timeoutSeconds, TimeUnit.SECONDS)

                logger?.info("✅ Started $tag: $compName")
                startedProxies?.add(proxy)
            } catch (e: TimeoutException) {
                var msg = "⏱️ Timeout: Component [$compName] failed to start within $timeoutSeconds seconds."
                try {
                    proxy.stop()
                } catch (ex: Exception) {
                    msg += "\n⚠️ Failed to stop $tag after start timeout: $compName - ${ex.message}"
                }

                ctx.remove(proxy)
                platformAdapter?.unregisterAutoCall(proxy.getName())
                handleStartError(msg, e)
            } catch (t: Exception) {
                if (t is InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                var msg = "❌ Failed to start $tag [$compName]."
                try {
                    proxy.stop()
                } catch (ex: Exception) {
                    msg += "\n⚠️ Failed to stop $tag after start up error: $compName - ${ex.message}"
                }

                ctx.remove(proxy)
                platformAdapter?.unregisterAutoCall(proxy.getName())
                handleStartError(msg, t)
            }
        }
    }

    private fun stopComponents(): Boolean {
        val proxies = startedProxies
        if (proxies.isNullOrEmpty()) return true

        var success = true
        Collections.reverse(proxies)
        for (p in proxies) {
            try {
                p.stop()
            } catch (e: Exception) {
                success = false
                logger?.warning("⚠️ Failed to stop $p: ${e.message}")
            }
        }

        proxies.clear()
        return success
    }

    private fun sortMetaObjects(list: List<MetaObject>): List<MetaObject> {
        val map = list.associateBy { it.getName() ?: "" }
        val sorted = ArrayList<MetaObject>()
        val visited = HashSet<String>()
        val stack = HashSet<String>()

        for (m in list) {
            try {
                visit(m, map, sorted, visited, stack)
            } catch (e: Exception) {
                logger?.info("Sort error: ${e.message}")
            }
        }
        return sorted
    }

    @Throws(Exception::class)
    private fun visit(
        m: MetaObject,
        map: Map<String, MetaObject>,
        sorted: MutableList<MetaObject>,
        visited: MutableSet<String>,
        stack: MutableSet<String>
    ) {
        val mName = m.getName() ?: ""
        if (visited.contains(mName)) return
        if (stack.contains(mName)) throw Exception("Circular dependency detected at: $mName")

        stack.add(mName)
        val deps = m.getDependencies()
        for (dName in deps) {
            val dm = map[dName]
            if (dm != null) {
                visit(dm, map, sorted, visited, stack)
            }
        }
        stack.remove(mName)
        visited.add(mName)
        sorted.add(m)
    }
}
