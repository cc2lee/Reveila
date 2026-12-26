package com.reveila.aegin.ime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.reveila.aegin.bridge.AeginUserPreferencesCodec
import com.reveila.aegin.bridge.PlatformEngineBridge
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.uiTextFor
import com.reveila.aegin.voice.PlatformVoiceController
import com.reveila.voice.VoiceCaptureMode

/**
 * "Aegin Voice Input" — a lightweight on-device voice transcription keyboard (IME) that mirrors the
 * in-app Aegin Voice Input pane: tap the mic, speak, watch the live transcript, and insert it into
 * the host app's focused field.
 *
 * The "Auto Send: On/Off" toggle mirrors the in-app behaviour:
 *  - On  -> the final transcript is inserted into the host field immediately.
 *  - Off -> the transcript is staged in the editable field for review/edit, then inserted on tap.
 */
class AeginVoiceInputService : InputMethodService() {

    private var micButton: Button? = null
    private var autoSendButton: Button? = null
    private var insertButton: Button? = null
    private var statusText: TextView? = null
    private var transcriptField: EditText? = null
    private var levelView: VoiceLevelView? = null

    private var isListening = false
    private var isTranscribing = false
    private var autoSend = true

    /**
     * True while the focused text field belongs to Aegin itself. Aegin has native voice input, so
     * this IME yields instead of opening a second voice pane over its own composer. It only serves
     * dictation for OTHER apps.
     */
    private var hostIsOwnApp = false

    private val bgColor = Color.parseColor("#08111F")
    private val surfaceColor = Color.parseColor("#0F1D33")
    private val borderColor = Color.parseColor("#1F3659")
    private val primaryColor = Color.parseColor("#2563EB")
    private val accentColor = Color.parseColor("#0EA5E9")
    private val textColor = Color.parseColor("#F1F5F9")
    private val mutedColor = Color.parseColor("#93B4D8")
    private val successColor = Color.parseColor("#10B981")
    private val dangerColor = Color.parseColor("#EF4444")

    override fun onCreate() {
        super.onCreate()
        // Ensure the shared bridge + voice controller have the application context available even
        // when the user opens this keyboard before (or without) launching the main Aegin UI.
        runCatching { PlatformEngineBridge.attachContext(applicationContext) }
        runCatching { PlatformVoiceController.attachAndroidHost(applicationContext, permissionRequester = {}) }
        autoSend = AeginUserPreferencesCodec
            .parse(runCatching { PlatformEngineBridge.loadUserPreferences() }.getOrNull())
            .voiceInputAutoSend
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /** Never show the voice keyboard over Aegin's own UI: voice there is handled in-app. */
    override fun onEvaluateInputViewShown(): Boolean = !hostIsOwnApp

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusText = TextView(this).apply {
            text = t("Tap Speak to start")
            setTextColor(mutedColor)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        header.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        autoSendButton = pillButton(autoSendLabel(), if (autoSend) successColor else surfaceColor, if (autoSend) Color.WHITE else mutedColor) { toggleAutoSend() }
        header.addView(autoSendButton)
        root.addView(header)

        levelView = VoiceLevelView(this)
        root.addView(levelView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26)).apply {
            topMargin = dp(6)
        })

        transcriptField = EditText(this).apply {
            hint = t("Transcript will appear here")
            setTextColor(textColor)
            setHintTextColor(mutedColor)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            showSoftInputOnFocus = false
            isSingleLine = false
            minLines = 1
            maxLines = 4
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(surfaceColor)
                setStroke(dp(1), borderColor)
            }
        }
        root.addView(transcriptField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        micButton = pillButton(t("Speak"), primaryColor, Color.WHITE) { toggleListening() }
        controls.addView(micButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        insertButton = pillButton(t("Insert"), accentColor, Color.WHITE) { commitTranscript() }
        controls.addView(insertButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })
        val clearButton = pillButton(t("Clear"), surfaceColor, mutedColor) { clearTranscript() }
        controls.addView(clearButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })
        val closeButton = pillButton(t("Close"), surfaceColor, mutedColor) { requestHideSelf(0) }
        controls.addView(closeButton)
        root.addView(controls)

        updateUi()
        return root
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        hostIsOwnApp = attribute?.packageName == packageName
        autoSend = AeginUserPreferencesCodec
            .parse(runCatching { PlatformEngineBridge.loadUserPreferences() }.getOrNull())
            .voiceInputAutoSend
        stopListeningQuietly()
        transcriptField?.setText("")
        levelView?.setLevel(0f)
        statusText?.text = t("Tap Speak to start")
        updateUi()
    }

    override fun onFinishInput() {
        stopListeningQuietly()
        super.onFinishInput()
    }

    private fun stopListeningQuietly() {
        if (isListening) {
            runCatching { PlatformVoiceController.stopListening() }
        }
        isListening = false
        isTranscribing = false
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun toggleListening() {
        if (isTranscribing) return
        if (isListening) {
            isListening = false
            runCatching { PlatformVoiceController.stopListening() }
            statusText?.text = t("Transcribing…")
            updateUi()
            return
        }
        if (!hasMicPermission()) {
            statusText?.text = t("Grant microphone permission in Aegin first")
            return
        }
        val mode = when {
            PlatformVoiceController.isOsSpeechRecognizerAvailable -> VoiceCaptureMode.OS_SPEECH_RECOGNIZER
            PlatformVoiceController.isWhisperLocalAvailable -> VoiceCaptureMode.WHISPER_LOCAL_PCM
            else -> VoiceCaptureMode.OS_SPEECH_RECOGNIZER
        }
        val prefix = transcriptField?.text?.toString()?.trim().orEmpty()
        isListening = true
        statusText?.text = t("Listening…")
        updateUi()
        PlatformVoiceController.startListening(
            mode = mode,
            autoStopOnSilence = true,
            onPartial = { partial ->
                statusText?.text = t("Listening…")
                val combined = if (prefix.isBlank()) partial else "$prefix $partial"
                transcriptField?.setText(combined)
                transcriptField?.setSelection(transcriptField?.text?.length ?: 0)
                updateUi()
            },
            onFinal = { finalText ->
                isListening = false
                isTranscribing = false
                levelView?.setLevel(0f)
                val combined = if (prefix.isBlank()) finalText else "$prefix $finalText"
                transcriptField?.setText(combined)
                transcriptField?.setSelection(transcriptField?.text?.length ?: 0)
                statusText?.text = if (autoSend) t("Sent") else t("Ready — edit and tap Insert")
                updateUi()
                if (autoSend && combined.isNotBlank()) {
                    insertIntoEditor(combined)
                }
            },
            onRmsLevel = { level -> levelView?.setLevel(level) },
            onError = { err ->
                isListening = false
                isTranscribing = false
                statusText?.text = err
                levelView?.setLevel(0f)
                updateUi()
            },
            onStatusUpdate = { status -> statusText?.text = status }
        )
    }

    private fun commitTranscript() {
        val text = transcriptField?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            requestHideSelf(0)
            return
        }
        insertIntoEditor(text)
    }

    private fun insertIntoEditor(text: String) {
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        transcriptField?.setText("")
        statusText?.text = if (autoSend) t("Sent") else t("Inserted")
        updateUi()
    }

    private fun clearTranscript() {
        stopListeningQuietly()
        transcriptField?.setText("")
        levelView?.setLevel(0f)
        statusText?.text = t("Tap Speak to start")
        updateUi()
    }

    private fun toggleAutoSend() {
        autoSend = !autoSend
        val prefs = AeginUserPreferencesCodec
            .parse(runCatching { PlatformEngineBridge.loadUserPreferences() }.getOrNull())
        runCatching {
            PlatformEngineBridge.saveUserPreferences(
                AeginUserPreferencesCodec.encode(prefs.copy(voiceInputAutoSend = autoSend))
            )
        }
        updateUi()
    }

    private fun t(english: String): String = uiTextFor(
        AppLanguage.fromCode(runCatching { PlatformEngineBridge.getStorageItem("app_language") }.getOrNull()),
        english
    )

    private fun autoSendLabel(): String = if (autoSend) t("Auto Send: On") else t("Auto Send: Off")

    private fun updateUi() {
        micButton?.text = if (isListening) t("Stop") else t("Speak")
        micButton?.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(if (isListening) dangerColor else primaryColor)
            setStroke(dp(1), borderColor)
        }
        autoSendButton?.text = autoSendLabel()
        autoSendButton?.setTextColor(if (autoSend) Color.WHITE else mutedColor)
        autoSendButton?.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(if (autoSend) successColor else surfaceColor)
            setStroke(dp(1), borderColor)
        }
        val hasText = transcriptField?.text?.toString()?.isNotBlank() == true
        insertButton?.isEnabled = hasText || isListening
    }

    private fun pillButton(label: String, bg: Int, fg: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(fg)
            textSize = 12f
            isAllCaps = false
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(bg)
                setStroke(dp(1), borderColor)
            }
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    /** Simple centered-bar waveform driven by the live microphone RMS level. */
    private class VoiceLevelView(context: Context) : View(context) {
        private var level: Float = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0EA5E9")
            style = Paint.Style.FILL
        }
        fun setLevel(value: Float) {
            level = value.coerceIn(0f, 1f)
            invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            val bars = 24
            val gap = width / (bars * 4f)
            val barW = (width - gap * (bars + 1)) / bars
            val cy = height / 2f
            for (i in 0 until bars) {
                val centerFactor = 1f - kotlin.math.abs((i - bars / 2f) / (bars / 2f))
                val amp = (0.14f + 0.86f * level * (0.45f + 0.55f * centerFactor)).coerceIn(0.1f, 1f)
                val h = height * amp
                val x = gap + i * (barW + gap)
                canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
            }
        }
    }
}
