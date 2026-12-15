package com.reveila.aegin

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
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
import com.reveila.aegin.ui.AeginApp
import com.reveila.aegin.voice.PlatformVoiceController

class MainActivity : ComponentActivity() {
    private lateinit var folderPickerLauncher: ActivityResultLauncher<Uri?>
    private lateinit var fileImporterLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var audioPermissionLauncher: ActivityResultLauncher<String>
    private var lastAppliedDarkTheme: Boolean = true
    private var pendingSharedDraft by mutableStateOf<String?>(null)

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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        handleShareIntent(intent)
        PlatformEngineBridge.attachContext(applicationContext)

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

        audioPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            PlatformVoiceController.onMicPermissionResult(granted)
        }
        PlatformVoiceController.attachAndroidHost(
            context = applicationContext,
            permissionRequester = { audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        )

        // Foreground service and Reveila engine startup are launched asynchronously after the
        // first Compose frame renders (via AeginApp -> AeginBridge.startService()) so cold launch
        // never blocks the UI thread or starves SystemUI transitions.
        setContent {
            AeginApp(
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            LlamaJniBridge.scheduleRelease()
            PlatformEngineBridge.releaseLocalModelBlocking()
        }
    }
}
