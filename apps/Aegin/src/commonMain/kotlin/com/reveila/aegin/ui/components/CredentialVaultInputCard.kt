package com.reveila.aegin.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.ui.theme.AeginIconLabel
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.theme.LocalAeginColors
import kotlinx.coroutines.launch
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.LocalAppLanguage
import com.reveila.aegin.ui.i18n.uiTextFor

/**
 * Secure, zero-trust Credential Input Card linked to a target URL / URI.
 *
 * Lets the user enter either a Username + Password (`WEBSITE_LOGIN`) or an API Key / Token (`API_KEY`)
 * and saves it encrypted into Reveila's PasswordManager & SecretManager so autonomous agents can
 * use it safely without the user ever typing plaintext secrets into the Assistant chat.
 */
@Composable
fun CredentialVaultInputDialog(
    visible: Boolean,
    initialUrl: String = "",
    onDismiss: () -> Unit,
    onSavedAndReferenceInChat: ((safeReferencePrompt: String, receiptMessage: String) -> Unit)? = null,
    onSavedOnly: ((receiptMessage: String) -> Unit)? = null
) {
    if (!visible) return

    val theme = LocalAeginColors.current
    val uiLanguage = LocalAppLanguage.current
    val scope = rememberCoroutineScope()

    var mode by remember(visible) { mutableStateOf("WEBSITE_LOGIN") } // "WEBSITE_LOGIN" | "API_KEY"
    var urlOrUri by remember(visible, initialUrl) { mutableStateOf(initialUrl) }
    var username by remember(visible) { mutableStateOf("") }
    var secretValue by remember(visible) { mutableStateOf("") }
    var keyName by remember(visible) { mutableStateOf("") }
    var revealSecret by remember(visible) { mutableStateOf(false) }
    var isSaving by remember(visible) { mutableStateOf(false) }
    var statusMessage by remember(visible) { mutableStateOf("") }
    var statusIsError by remember(visible) { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = theme.text,
        unfocusedTextColor = theme.text,
        focusedBorderColor = theme.primary,
        unfocusedBorderColor = theme.glassBorder,
        focusedLabelColor = theme.primary,
        unfocusedLabelColor = theme.subText,
        cursorColor = theme.primary
    )

    fun submit(insertReferenceInChat: Boolean) {
        val cleanUrl = urlOrUri.trim()
        if (cleanUrl.isEmpty()) {
            statusIsError = true
            statusMessage = uiTextFor(uiLanguage, "Enter a target URL or URI (e.g., https://portal.example.com).")
            return
        }
        if (mode == "WEBSITE_LOGIN" && username.trim().isEmpty()) {
            statusIsError = true
            statusMessage = uiTextFor(uiLanguage, "Enter a username or email for this login.")
            return
        }
        if (secretValue.isBlank()) {
            statusIsError = true
            statusMessage = if (mode == "WEBSITE_LOGIN") uiTextFor(uiLanguage, "Enter a password.") else uiTextFor(uiLanguage, "Enter an API key or bearer token.")
            return
        }

        isSaving = true
        statusMessage = ""
        statusIsError = false
        scope.launch {
            val receipt = AeginBridge.saveUrlCredentialToVault(
                urlOrUri = cleanUrl,
                credentialType = mode,
                username = username.trim(),
                secretValue = secretValue,
                secretKeyName = keyName.trim()
            )
            isSaving = false
            if (receipt.ok) {
                // Immediately clear plaintext secret from UI memory
                secretValue = ""
                if (insertReferenceInChat && onSavedAndReferenceInChat != null) {
                    val safePrompt = if (mode == "WEBSITE_LOGIN") {
                        "Use my saved vault login for $cleanUrl (${receipt.secretRef})."
                    } else {
                        "Use my saved vault API key for $cleanUrl (${receipt.secretRef})."
                    }
                    onSavedAndReferenceInChat(safePrompt, receipt.message)
                    onDismiss()
                } else {
                    onSavedOnly?.invoke(receipt.message)
                    statusIsError = false
                    statusMessage = "Saved! Reference: ${receipt.secretRef}"
                }
            } else {
                statusIsError = true
                statusMessage = receipt.message
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(22.dp))
                .background(theme.card)
                .border(1.5.dp, theme.primary.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                .padding(18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    AeginIconLabel(
                        icon = AeginIconType.LOCK,
                        text = uiText("Save Credential To Password Vault"),
                        tint = theme.primary,
                        textColor = theme.text,
                        iconSize = 16.dp,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Encrypted locally for autonomous agents — never enters chat in plain text."),
                        color = theme.subText,
                        fontSize = 11.sp
                    )
                }
                Text(
                    text = "✕",
                    color = theme.subText,
                    fontSize = 16.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !isSaving) { onDismiss() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            // Credential Type Switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val loginSelected = mode == "WEBSITE_LOGIN"
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (loginSelected) theme.primary.copy(alpha = 0.18f) else theme.cardAlt)
                        .border(
                            1.dp,
                            if (loginSelected) theme.primary else theme.glassBorder,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { mode = "WEBSITE_LOGIN"; statusMessage = "" }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.KEY,
                        text = uiText("Username & Password"),
                        tint = if (loginSelected) theme.primary else theme.subText,
                        iconSize = 13.dp,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        spacing = 5.dp
                    )
                }

                val apiSelected = mode == "API_KEY"
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (apiSelected) theme.cyan.copy(alpha = 0.18f) else theme.cardAlt)
                        .border(
                            1.dp,
                            if (apiSelected) theme.cyan else theme.glassBorder,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { mode = "API_KEY"; statusMessage = "" }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.BOLT,
                        text = uiText("API Key / Token"),
                        tint = if (apiSelected) theme.cyan else theme.subText,
                        iconSize = 13.dp,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        spacing = 5.dp
                    )
                }
            }

            // Target URL / URI
            OutlinedTextField(
                value = urlOrUri,
                onValueChange = { urlOrUri = it },
                label = { Text(uiText("Target URL / URI")) },
                placeholder = {
                    Text(
                        if (mode == "WEBSITE_LOGIN") "https://portal.example.com/login" else "https://api.example.com/v1",
                        fontSize = 12.sp
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = fieldColors
            )

            if (mode == "WEBSITE_LOGIN") {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(uiText("Username / Email")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors
                )
            } else {
                OutlinedTextField(
                    value = keyName,
                    onValueChange = { keyName = it },
                    label = { Text(uiText("Secret Key Name (Optional)")) },
                    placeholder = { Text(uiText("Auto-derived from URL if blank (e.g. api:stripe.com)"), fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors
                )
            }

            // Masked Secret Field + Show/Hide Toggle
            OutlinedTextField(
                value = secretValue,
                onValueChange = { secretValue = it },
                label = { Text(if (mode == "WEBSITE_LOGIN") "Password" else uiText("API Key / Bearer Token")) },
                singleLine = true,
                visualTransformation = if (revealSecret) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Text(
                        text = if (revealSecret) "Hide" else "Show",
                        color = theme.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable { revealSecret = !revealSecret }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                colors = fieldColors
            )

            // Zero-Trust Security Notice
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.success.copy(alpha = 0.10f))
                    .border(1.dp, theme.success.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
                    .padding(10.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    AeginVectorIcon(
                        type = AeginIconType.SHIELD,
                        tint = theme.success,
                        size = 15.dp,
                        strokeWidth = 1.6.dp
                    )
                    Text(
                        text = uiText("Stored encrypted in Reveila Password & Secret Vault. Autonomous agents receive only a masked reference (SEC:...) and inject credentials blindly at runtime."),
                        color = theme.text,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (statusMessage.isNotBlank()) {
                Text(
                    text = statusMessage,
                    color = if (statusIsError) theme.danger else theme.success,
                    fontSize = 12.sp,
                    fontFamily = if (!statusIsError) FontFamily.Monospace else FontFamily.Default,
                    fontWeight = FontWeight.Medium
                )
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(theme.cardAlt)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(12.dp))
                        .clickable(enabled = !isSaving) { submit(insertReferenceInChat = false) }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isSaving) "Saving..." else uiText("Save to Vault"),
                        color = theme.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (onSavedAndReferenceInChat != null) {
                    Box(
                        modifier = Modifier
                            .weight(1.3f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(theme.primary)
                            .clickable(enabled = !isSaving) { submit(insertReferenceInChat = true) }
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isSaving) "Saving..." else uiText("Save & Reference in Chat"),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
