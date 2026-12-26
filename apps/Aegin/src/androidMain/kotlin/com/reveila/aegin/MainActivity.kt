package com.reveila.aegin

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import com.reveila.aegin.bridge.LlamaJniBridge
import com.reveila.aegin.bridge.PlatformEngineBridge
import com.reveila.aegin.diagnostics.PlatformSupportDiagnostics
import com.reveila.aegin.marketplace.PlatformMarketplaceBridge
import com.reveila.aegin.ui.AeginApp
import com.reveila.aegin.ui.AeginWindowController
import com.reveila.aegin.ui.AeginWindowUiState
import com.reveila.aegin.ui.mascot.AeginMascotController
import com.reveila.aegin.ui.mascot.AndroidOverlayMascotHost
import com.reveila.aegin.voice.PlatformVoiceController

class MainActivity : ComponentActivity() {
    private lateinit var folderPickerLauncher: ActivityResultLauncher<Uri?>
    private lateinit var fileImporterLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var allFilesAccessLauncher: ActivityResultLauncher<Intent>
    private lateinit var legacyStoragePermissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var audioPermissionLauncher: ActivityResultLauncher<String>
    private var lastAppliedDarkTheme: Boolean = true
    private var pendingSharedDraft by mutableStateOf<String?>(null)
    private val mascotController = AeginMascotController()
    private val windowController = AeginWindowController(
        initial = AeginWindowUiState(isMinimized = false, isStandaloneWindow = false, supportsMinimize = true),
        onMinimize = { minimizeToCompanion() },
        onRestore = { restoreFromCompanion() },
        onRequestOverlayPermission = { requestOverlayPermission() }
    )
    private var overlayMascotHost: AndroidOverlayMascotHost? = null
    private var awaitingOverlayPermissionForMinimize = false
    private val backgroundMemoryHandler = Handler(Looper.getMainLooper())
    private val backgroundMemoryReleaseRunnable = Runnable {
        PlatformEngineBridge.releaseLocalMemoryOnBackground(aggressive = false)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
            val combined = when {
                sharedSubject.isNotBlank() && sharedText.isNotBlank() && !sharedText.contains(sharedSubject, ignoreCase = true) ->
                    "Shared page: $sharedSubject\n$sharedText\n\n"
                sharedText.isNotBlank() ->
                    "Shared content:\n$sharedText\n\n"
                sharedSubject.isNotBlank() ->
                    "Shared content:\n$sharedSubject\n\n"
                else -> ""
            }
            if (combined.isNotBlank()) {
                pendingSharedDraft = combined
            }
        }
    }

    /**
     * Handles device default-assistant invocations (ACTION_ASSIST / VOICE_ASSIST) by routing the
     * recognized or typed query into the Aegin composer via [pendingSharedDraft].
     */
    private fun handleAssistantIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        if (action != Intent.ACTION_ASSIST && action != "android.intent.action.VOICE_ASSIST") return
        val query = extractAssistantQuery(intent)
        if (query.isNotBlank()) {
            pendingSharedDraft = query
        }
    }

    private fun extractAssistantQuery(intent: Intent): String {
        intent.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            ?.mapNotNull { it?.trim() }
            ?.firstOrNull { it.isNotBlank() }
            ?.let { return it }
        intent.getStringExtra(android.app.SearchManager.QUERY)?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        return ""
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        handleShareIntent(intent)
        handleAssistantIntent(intent)
        PlatformEngineBridge.attachContext(applicationContext)
        PlatformMarketplaceBridge.attachActivity(this)
        PlatformSupportDiagnostics.attachAndroidHost(this)
        overlayMascotHost = AndroidOverlayMascotHost(
            context = applicationContext,
            controller = mascotController,
            onMascotTapped = { runOnUiThread { restoreFromCompanion(bringToFront = true) } }
        )
        windowController.setStandaloneWindow(isInMultiWindowMode)
        windowController.setOverlayPermissionGranted(Settings.canDrawOverlays(this))

        folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            PlatformEngineBridge.onSystemFolderPicked(uri)
        }
        PlatformEngineBridge.attachFolderPicker {
            folderPickerLauncher.launch(null)
        }

        fileImporterLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
            PlatformEngineBridge.onSystemFilesPicked(uris)
        }
        PlatformEngineBridge.attachFileImporter {
            fileImporterLauncher.launch(arrayOf("*/*"))
        }

        allFilesAccessLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                true
            }
            PlatformEngineBridge.onStoragePermissionResult(granted)
        }
        legacyStoragePermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            PlatformEngineBridge.onStoragePermissionResult(results.values.all { it })
        }
        PlatformEngineBridge.attachStoragePermissionRequester {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val appIntent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                try {
                    allFilesAccessLauncher.launch(appIntent)
                } catch (_: Exception) {
                    allFilesAccessLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                legacyStoragePermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                )
            }
        }

        audioPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            PlatformVoiceController.onMicPermissionResult(granted)
        }
        PlatformEngineBridge.attachHostActivity(this)
        PlatformVoiceController.attachAndroidHost(
            context = applicationContext,
            permissionRequester = { audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            keepScreenOnSetter = { keepOn ->
                runOnUiThread {
                    if (keepOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        )

        // Foreground service and Reveila engine startup are launched asynchronously after the
        // first Compose frame renders (via AeginApp -> AeginBridge.startService()) so cold launch
        // never blocks the UI thread or starves SystemUI transitions.
        setContent {
            AeginApp(
                mascotController = mascotController,
                windowController = windowController,
                sharedDraftText = pendingSharedDraft,
                onConsumedSharedDraft = { pendingSharedDraft = null },
                onDarkThemeChanged = { dark ->
                    if (dark == lastAppliedDarkTheme) return@AeginApp
                    lastAppliedDarkTheme = dark
                    val style = if (dark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(
                        statusBarStyle = style,
                        navigationBarStyle = style
                    )
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
            )
        }
    }

    /** Collapses Aegin into the floating mascot dot (full-screen "Minimize" action). */
    private fun minimizeToCompanion() {
        runOnUiThread {
            if (!Settings.canDrawOverlays(this)) {
                windowController.setOverlayPermissionGranted(false)
                requestOverlayPermission()
                return@runOnUiThread
            }
            // Attach the floating dot *before* sending the task to the back: if the WindowManager
            // rejects the overlay (permission revoked after the check above, or policy block) the
            // user must never be left with neither the window nor the dot.
            val overlayShown = overlayMascotHost?.show() == true
            if (!overlayShown) {
                windowController.setOverlayPermissionGranted(false)
                windowController.setMinimized(false)
                if (!Settings.canDrawOverlays(this)) requestOverlayPermission()
                return@runOnUiThread
            }
            windowController.setMinimized(true)
            moveTaskToBack(true)
        }
    }

    /** Opens the OS "Display over other apps" screen so the user can grant the overlay permission. */
    private fun requestOverlayPermission() {
        awaitingOverlayPermissionForMinimize = true
        val appIntent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(appIntent)
        } catch (_: Exception) {
            awaitingOverlayPermissionForMinimize = false
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) {
            }
        }
    }

    /** Restores Aegin from the floating mascot dot (optionally bringing the activity to front). */
    private fun restoreFromCompanion(bringToFront: Boolean = false) {
        runOnUiThread {
            windowController.setMinimized(false)
            if (bringToFront) {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
            }
            // Dismiss the dot *after* requesting the foreground window: starting an activity from
            // the background relies on the app still owning a visible window on Android 12+.
            overlayMascotHost?.dismiss()
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        windowController.setStandaloneWindow(isInMultiWindowMode)
    }

    override fun onStart() {
        super.onStart()
        backgroundMemoryHandler.removeCallbacks(backgroundMemoryReleaseRunnable)
    }

    override fun onResume() {
        super.onResume()
        PlatformEngineBridge.triggerBackgroundDeltaScan()
        val canOverlay = Settings.canDrawOverlays(this)
        windowController.setOverlayPermissionGranted(canOverlay)
        if (awaitingOverlayPermissionForMinimize) {
            awaitingOverlayPermissionForMinimize = false
            if (canOverlay) {
                minimizeToCompanion()
                return
            }
        }
        // Returning to the foreground (e.g., tapping the Recents card, launcher icon, or an intent)
        // must always present the normal window, never the minimized floating dot.
        if (windowController.state.value.isMinimized) {
            restoreFromCompanion(bringToFront = false)
        }
    }

    override fun onStop() {
        super.onStop()
        // When the user switches away from Aegin (e.g., to another app), free idle native LLM/Whisper
        // weights after a brief grace window so our Foreground Service does not starve Android LMK
        // and cause other apps to lose state. The model lazily reloads on the next local prompt.
        backgroundMemoryHandler.removeCallbacks(backgroundMemoryReleaseRunnable)
        backgroundMemoryHandler.postDelayed(backgroundMemoryReleaseRunnable, 5_000L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        handleAssistantIntent(intent)
    }

    override fun onDestroy() {
        backgroundMemoryHandler.removeCallbacks(backgroundMemoryReleaseRunnable)
        PlatformMarketplaceBridge.detachActivity(this)
        overlayMascotHost?.dismiss()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                PlatformEngineBridge.releaseLocalMemoryOnBackground(aggressive = true)
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                PlatformEngineBridge.releaseLocalMemoryOnBackground(aggressive = false)
            }
        }
    }
}
