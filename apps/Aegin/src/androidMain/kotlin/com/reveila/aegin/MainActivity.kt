package com.reveila.aegin

import android.content.ComponentCallbacks2
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import com.reveila.aegin.bridge.LlamaJniBridge
import com.reveila.aegin.bridge.PlatformEngineBridge
import com.reveila.aegin.ui.AeginApp

class MainActivity : ComponentActivity() {
    private lateinit var folderPickerLauncher: ActivityResultLauncher<Uri?>
    private lateinit var fileImporterLauncher: ActivityResultLauncher<Array<String>>
    private var lastAppliedDarkTheme: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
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

        // Foreground service and Reveila engine startup are launched asynchronously after the
        // first Compose frame renders (via AeginApp -> AeginBridge.startService()) so cold launch
        // never blocks the UI thread or starves SystemUI transitions.
        setContent {
            AeginApp(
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

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            LlamaJniBridge.scheduleRelease()
            PlatformEngineBridge.releaseLocalModelBlocking()
        }
    }
}
