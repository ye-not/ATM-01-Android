package com.yenot.atm01.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.viewinterop.AndroidView
import com.yenot.atm01.core.designsystem.theme.*
import com.yenot.atm01.data.live.*
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText

@Composable
internal fun FlightCredit() {
    val text = buildAnnotatedString {
        withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) {
            withLink(LinkAnnotation.Url("https://adsb.fi/")) { append("adsb.fi") }
            append(" · ")
            withLink(LinkAnnotation.Url("https://www.adsb.lol/docs/open-data/api")) { append("adsb.lol ODbL") }
            append(" · ")
            withLink(LinkAnnotation.Url("https://flyitalyadsb.com/")) { append("FlyItalyADSB") }
            append("  ·  ")
            withLink(LinkAnnotation.Url("https://creativecommons.org/licenses/by-sa/4.0/")) { append("CC BY-SA 4.0") }
        }
    }
    Text(text, color = AtmColors.Primary, style = AtmTypography.InstrumentLabel)
}

@Composable
internal fun DataSources(saved: ProviderSetting, draft: ProviderEdit?, enabled: Boolean, change: (ProviderEdit) -> Unit) {
    var entering by remember { mutableStateOf(false) }
    val seconds = draft?.seconds ?: saved.seconds
    val token = draft?.replacement
    val removed = draft?.remove == true
    val ready = !removed && (saved.hasKey || token != null)
    val active = draft?.enabled ?: saved.enabled
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun dismiss() {
        entering = false
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
    val options = draft?.public ?: saved.public
    fun updatePublic(next: PublicOptions) {
        change(ProviderEdit(active,seconds,token,removed,next,draft?.editFly ?: false))
    }
    val editable = enabled && saved.fault != "LOADING"
    Section("DATA SOURCES") {
        FlightCredit()
        SettingSwitch("FlyItalyADSB · FREE", active, editable && ready) {
            change(ProviderEdit(it, seconds, token, removed, options))
        }
        val key = when {
            removed -> "DELETE PENDING"
            token != null -> "CHANGE PENDING"
            saved.hasKey -> "SAVED · ${saved.auth}"
            else -> "REQUIRED"
        }
        Text("API KEY   /   $key", style = AtmTypography.InstrumentLabel, color = AtmColors.TextPrimary)
        saved.pause?.let { Text(it, color = AtmColors.Caution, style = AtmTypography.Status) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ entering = true }, enabled = editable) { Text(if (ready) "REPLACE KEY" else "ENTER KEY") }
            OutlinedButton({ change(ProviderEdit(false, seconds, remove = true, public = options)) },
                enabled = editable && (ready || saved.fault != null)) { Text("DELETE KEY") }
        }
        SettingChoice("Poll interval", seconds, pollSeconds, editable, { "$it s" }) {
            change(ProviderEdit(active, it, token, removed, options))
        }
        Text("LOCAL 32 DAYS   ${saved.used} / $LOCAL_LIMIT   ·   FREE 300000 / MONTH",
            color = AtmColors.TextSecondary, style = AtmTypography.InstrumentLabel)
        Text("Local attempts only. Other clients may use the same quota. Applying changes stops real LIVE.",
            color = AtmColors.TextSecondary, style = AtmTypography.Status)
        SettingSwitch("ADS-B.fi · personal use only", options.fi, editable) { updatePublic(options.copy(fi = it)) }
        SettingChoice("ADS-B.fi interval", options.seconds, fiIntervals, editable, { "$it s" }) {
            updatePublic(options.copy(seconds = it))
        }
        SettingSwitch("ADS-B.lol · 180 s · 500/day per IP", options.lol, editable) {
            updatePublic(options.copy(lol = it))
        }
        for (channel in saved.channels) {
            Text("${channel.name} · local today ${channel.used}  ${channel.pause.orEmpty()}",
                color = AtmColors.TextSecondary, style = AtmTypography.Status)
        }
    }
    if (entering) KeyEntry(::dismiss) {
        change(ProviderEdit(active, seconds, it, public = options))
        dismiss()
    }
}

@Composable
private fun KeyEntry(close: () -> Unit, accept: (String) -> Unit) {
    var input by remember { mutableStateOf<EditText?>(null) }
    var invalid by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { input?.text?.clear() } }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = close,
        title = { Text("FlyItalyADSB / API KEY") },
        text = {
            Column {
                AndroidView(modifier = Modifier.fillMaxWidth().testTag("privateKeyInput"), factory = { context ->
                    EditText(context).apply {
                        isSaveEnabled = false
                        isSaveFromParentEnabled = false
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                        }
                        isSingleLine = true
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                        transformationMethod = PasswordTransformationMethod.getInstance()
                        setTextColor(android.graphics.Color.WHITE)
                        input = this
                    }
                })
                if (invalid) Text("Enter a key without spaces.", color = AtmColors.Warning)
            }
        },
        confirmButton = { TextButton({
            val value = input?.text?.toString().orEmpty()
            if (validToken(value)) accept(value) else invalid = true
        }) { Text("USE KEY") } },
        dismissButton = { TextButton(close) { Text("CANCEL") } }
    )
}
