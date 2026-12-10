package app.sucareto.hidora.profile.fido.ui

import android.os.CancellationSignal
import android.os.SystemClock
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import app.sucareto.hidora.R
import app.sucareto.hidora.core.profile.LocalDeviceReconnect
import app.sucareto.hidora.profile.fido.Ctap2
import app.sucareto.hidora.profile.fido.FidoEventType
import app.sucareto.hidora.profile.fido.FIDO_QUICK_MODE_MS
import app.sucareto.hidora.profile.fido.canVerifyUser
import app.sucareto.hidora.profile.fido.verifyUser
import app.sucareto.hidora.profile.fido.FidoPrompt
import app.sucareto.hidora.profile.fido.PresenceAction
import app.sucareto.hidora.profile.fido.PresenceResult
import app.sucareto.hidora.profile.fido.VaultStatus
import app.sucareto.hidora.ui.settings.SettingsNote
import app.sucareto.hidora.ui.settings.SettingsScaffold
import app.sucareto.hidora.ui.settings.SettingsSection
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

class FidoEvent(val time: Long, val type: FidoEventType, val detail: String?)

class QuickModeState(val until: Long, val start: () -> Unit, val stop: () -> Unit)

private const val WINK_DISPLAY_MS = 2000L
private const val COUNTDOWN_TICK_MS = 1000L
private val RESET_WINDOW_SECONDS = TimeUnit.MILLISECONDS.toSeconds(Ctap2.RESET_WINDOW_MS).toInt()
private val QUICK_MODE_MINUTES = TimeUnit.MILLISECONDS.toMinutes(FIDO_QUICK_MODE_MS).toInt()

@Composable
fun FidoScreen(
    status: VaultStatus,
    events: List<FidoEvent>,
    winkAt: Long,
    quickMode: QuickModeState?,
    onLeave: () -> Unit
) {
    val context = LocalContext.current
    val reconnect = LocalDeviceReconnect.current
    var winking by remember { mutableStateOf(false) }
    LaunchedEffect(winkAt) {
        if (winkAt == 0L) return@LaunchedEffect
        winking = true
        delay(WINK_DISPLAY_MS)
        winking = false
    }
    val timePattern = remember(context) {
        DateFormat.getBestDateTimePattern(Locale.getDefault(), if (DateFormat.is24HourFormat(context)) "Hms" else "hmsa")
    }
    SettingsScaffold(title = stringResource(R.string.device_row_fido), onBack = onLeave) {
        Text(stringResource(R.string.fido_ready), style = MaterialTheme.typography.bodyLarge)
        if (winking) Text(stringResource(R.string.fido_wink), color = MaterialTheme.colorScheme.primary)
        when (status) {
            VaultStatus.Loading -> {}
            VaultStatus.Unreadable -> SettingsNote(stringResource(R.string.fido_vault_unreadable), warning = true)
            is VaultStatus.Ready -> {
                SettingsNote(stringResource(R.string.fido_passkey_count, status.credentials.size))
                PinStatusNote(status)
                if (!status.backedUp) SettingsNote(stringResource(R.string.fido_backup_needed), warning = true)
            }
        }
        SettingsNote(stringResource(R.string.fido_foreground_note))
        quickMode?.let { QuickModeControls(it) }
        if (reconnect != null) {
            SettingsSection(stringResource(R.string.action_reconnect))
            SettingsNote(pluralStringResource(R.plurals.fido_reconnect_note, RESET_WINDOW_SECONDS, RESET_WINDOW_SECONDS))
            OutlinedButton(onClick = reconnect, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_reconnect)) }
        }
        if (events.isNotEmpty()) {
            SettingsSection(stringResource(R.string.fido_recent))
            for (event in events) {
                val time = DateFormat.format(timePattern, event.time).toString()
                val text = listOfNotNull(time, stringResource(event.type.labelRes()), event.detail).joinToString("  ")
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
fun PinStatusNote(status: VaultStatus.Ready) {
    when {
        !status.pinSet -> SettingsNote(stringResource(R.string.fido_pin_not_set))
        status.pinRetries <= 0 -> SettingsNote(stringResource(R.string.fido_pin_blocked), warning = true)
        else -> SettingsNote(stringResource(R.string.fido_pin_set, status.pinRetries))
    }
}

@Composable
private fun QuickModeControls(state: QuickModeState) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.until) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            if (now >= state.until) break
            delay(COUNTDOWN_TICK_MS)
        }
    }
    val signal = remember { CancellationSignal() }
    DisposableEffect(Unit) { onDispose { signal.cancel() } }
    val title = stringResource(R.string.fido_quick_mode)
    val verifyTitle = stringResource(R.string.fido_verify_title)
    SettingsSection(title)
    SettingsNote(pluralStringResource(R.plurals.fido_quick_mode_summary, QUICK_MODE_MINUTES, QUICK_MODE_MINUTES))
    if (now < state.until) {
        val remaining = DateUtils.formatElapsedTime((state.until - now + COUNTDOWN_TICK_MS - 1) / COUNTDOWN_TICK_MS)
        SettingsNote(stringResource(R.string.fido_quick_mode_active, remaining))
        OutlinedButton(onClick = state.stop, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fido_quick_mode_stop)) }
        return
    }
    val available = canVerifyUser(context)
    if (!available) SettingsNote(stringResource(R.string.fido_quick_mode_unavailable), warning = true)
    OutlinedButton(
        onClick = { verifyUser(context, signal, verifyTitle, title, state.start) },
        enabled = available,
        modifier = Modifier.fillMaxWidth()
    ) { Text(pluralStringResource(R.plurals.fido_quick_mode_start, QUICK_MODE_MINUTES, QUICK_MODE_MINUTES)) }
}

private fun FidoEventType.labelRes(): Int = when (this) {
    FidoEventType.REGISTERED -> R.string.fido_event_register
    FidoEventType.SIGNED_IN -> R.string.fido_event_sign_in
    FidoEventType.SILENT_SIGN_IN -> R.string.fido_event_silent_sign_in
    FidoEventType.RESET -> R.string.fido_event_reset
    FidoEventType.PIN_SET -> R.string.fido_event_pin_set
    FidoEventType.PIN_CHANGED -> R.string.fido_event_pin_changed
    FidoEventType.CREDENTIAL_DELETED -> R.string.fido_event_deleted
    FidoEventType.CREDENTIAL_UPDATED -> R.string.fido_event_updated
}

@Composable
fun FidoPromptDialog(prompt: FidoPrompt) {
    val context = LocalContext.current
    val request = prompt.request
    val signal = remember(prompt) { CancellationSignal() }
    DisposableEffect(prompt) { onDispose { signal.cancel() } }
    val informational = request.action == PresenceAction.ALREADY_REGISTERED && !request.verifyUser
    val destructive = request.action == PresenceAction.RESET || request.action == PresenceAction.DELETE
    val title = stringResource(when (request.action) {
        PresenceAction.REGISTER -> R.string.fido_prompt_register
        PresenceAction.SIGN_IN -> R.string.fido_prompt_sign_in
        PresenceAction.ALREADY_REGISTERED -> R.string.fido_prompt_already_registered
        PresenceAction.VERIFY -> if (request.rpId == null) R.string.fido_prompt_manage else R.string.fido_prompt_verify
        PresenceAction.SELECT -> R.string.fido_prompt_select
        PresenceAction.RESET -> R.string.fido_prompt_reset
        PresenceAction.DELETE -> R.string.fido_prompt_delete
    })
    val body = when (request.action) {
        PresenceAction.RESET -> stringResource(R.string.fido_prompt_reset_text)
        PresenceAction.SELECT -> stringResource(R.string.fido_prompt_select_text)
        else -> listOfNotNull(request.rpId, request.userName?.takeIf { it.isNotEmpty() }).joinToString("\n")
    }
    val verifyTitle = stringResource(R.string.fido_verify_title)
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(title) },
        text = if (body.isEmpty()) null else {
            { Text(body) }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!request.verifyUser) {
                        prompt.complete(PresenceResult.APPROVED)
                        return@TextButton
                    }
                    verifyUser(context, signal, verifyTitle, request.rpId ?: title) { prompt.complete(PresenceResult.VERIFIED) }
                },
                colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.textButtonColors()
            ) {
                Text(stringResource(when {
                    informational -> R.string.fido_ok
                    request.action == PresenceAction.DELETE -> R.string.fido_delete_action
                    destructive -> R.string.fido_reset_action
                    request.verifyUser -> R.string.fido_verify_and_allow
                    else -> R.string.fido_allow
                }))
            }
        },
        dismissButton = if (informational) null else {
            { TextButton(onClick = { prompt.complete(PresenceResult.DENIED) }) { Text(stringResource(R.string.fido_deny)) } }
        }
    )
}
