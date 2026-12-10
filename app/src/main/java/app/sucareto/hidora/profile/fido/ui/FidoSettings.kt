package app.sucareto.hidora.profile.fido.ui

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import app.sucareto.hidora.R
import app.sucareto.hidora.profile.fido.BackupException
import app.sucareto.hidora.profile.fido.BitwardenImport
import app.sucareto.hidora.profile.fido.FidoVerification
import app.sucareto.hidora.profile.fido.ImportException
import app.sucareto.hidora.profile.fido.FidoSettings
import app.sucareto.hidora.profile.fido.FidoVault
import app.sucareto.hidora.profile.fido.ResidentCredential
import app.sucareto.hidora.profile.fido.VaultStatus
import app.sucareto.hidora.profile.fido.canVerifyUser
import app.sucareto.hidora.profile.fido.verifyUser
import app.sucareto.hidora.ui.settings.ChoiceSetting
import app.sucareto.hidora.ui.settings.SettingsNote
import app.sucareto.hidora.ui.settings.SettingsSection
import app.sucareto.hidora.ui.theme.Dimens
import app.sucareto.hidora.util.AppLog
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "FidoSettings"
private const val MIN_PASSPHRASE_LENGTH = 8
private const val BACKUP_MIME = "application/octet-stream"
private const val SSH_RP_ID = "ssh:"
private const val DATE_PATTERN = "yyyy-MM-dd"
private const val EXPORT_FILE_PREFIX = "hidora-security-key-"
private const val EXPORT_FILE_DATE = "yyyyMMdd"
private const val EXPORT_FILE_SUFFIX = ".bin"
private const val MAX_BACKUP_BYTES = 1 shl 20
private const val MAX_IMPORT_BYTES = 16 shl 20
private const val READ_CHUNK_BYTES = 8192

private fun ContentResolver.readLimited(uri: Uri, limit: Int, tooLarge: () -> Exception): ByteArray =
    checkNotNull(openInputStream(uri)).use { input ->
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(READ_CHUNK_BYTES)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            if (output.size() + n > limit) throw tooLarge()
            output.write(chunk, 0, n)
        }
        output.toByteArray()
    }

private class UiMessage(val res: Int, vararg args: Int) {
    val args: List<Int> = args.toList()
}

private sealed interface Pending {
    data object ExportPassphrase : Pending
    data object ConfirmRestore : Pending
    class RestorePassphrase(val uri: Uri) : Pending
    data object ConfirmReset : Pending
    data object ConfirmImport : Pending
    class ConfirmDelete(val credential: ResidentCredential) : Pending
}

@Composable
fun FidoSettingsContent() {
    val context = LocalContext.current
    val vault = FidoVault.get(context)
    val settings = FidoSettings.get(context)
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pending?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<UiMessage?>(null) }
    var exportPassphrase by remember { mutableStateOf<CharArray?>(null) }
    val dateFormat = remember { SimpleDateFormat(DATE_PATTERN, Locale.getDefault()) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { vault.load() } }
    val signal = remember { CancellationSignal() }
    DisposableEffect(Unit) { onDispose { signal.cancel() } }
    val verifyTitle = stringResource(R.string.fido_verify_title)
    val exportTitle = stringResource(R.string.fido_backup_export)
    val restoreTitle = stringResource(R.string.fido_backup_restore)
    val resetTitle = stringResource(R.string.fido_reset)

    fun afterVerification(subtitle: String, action: () -> Unit) {
        if (canVerifyUser(context)) verifyUser(context, signal, verifyTitle, subtitle, action) else action()
    }

    fun launchVaultOperation(block: suspend () -> UiMessage) {
        busy = true
        message = null
        scope.launch {
            message = try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "vault operation failed", e)
                UiMessage(when {
                    e is BackupException && e.reason == BackupException.Reason.PASSPHRASE -> R.string.fido_backup_wrong_passphrase
                    e is BackupException -> R.string.fido_backup_bad_file
                    e is ImportException && e.reason == ImportException.Reason.ENCRYPTED -> R.string.fido_import_encrypted
                    e is ImportException && e.reason == ImportException.Reason.EMPTY -> R.string.fido_import_empty
                    e is ImportException -> R.string.fido_import_bad_file
                    else -> R.string.fido_operation_failed
                })
            }
            busy = false
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
        val passphrase = exportPassphrase
        exportPassphrase = null
        if (uri == null || passphrase == null) {
            passphrase?.fill(' ')
            if (uri != null) {
                val _ = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                message = UiMessage(R.string.fido_operation_failed)
            }
            return@rememberLauncherForActivityResult
        }
        launchVaultOperation {
            try {
                val backup = vault.exportBackup(passphrase)
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(backup.bytes) }
                vault.markBackedUp(backup)
                UiMessage(R.string.fido_backup_exported)
            } catch (e: Exception) {
                val _ = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                throw e
            } finally {
                passphrase.fill(' ')
            }
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pending = Pending.RestorePassphrase(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        launchVaultOperation {
            val json = context.contentResolver.readLimited(uri, MAX_IMPORT_BYTES) { ImportException(ImportException.Reason.FORMAT) }
                .toString(Charsets.UTF_8)
            val result = BitwardenImport.parse(json)
            val added = vault.importResidents(result.credentials)
            UiMessage(R.string.fido_import_done, added, result.skipped + result.credentials.size - added)
        }
    }

    val status = vault.status
    SettingsSection(stringResource(R.string.fido_passkeys))
    when (status) {
        VaultStatus.Loading -> {}
        VaultStatus.Unreadable -> SettingsNote(stringResource(R.string.fido_vault_unreadable), warning = true)
        is VaultStatus.Ready -> {
            if (status.credentials.isEmpty()) SettingsNote(stringResource(R.string.fido_passkeys_empty))
            for (credential in status.credentials) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(credential.title(), style = MaterialTheme.typography.bodyLarge)
                        SettingsNote(
                            listOf(
                                credential.userName,
                                dateFormat.format(Date(credential.created)),
                                credential.algorithm.label,
                                if (credential.imported) stringResource(R.string.fido_imported) else ""
                            ).filter { it.isNotEmpty() }.joinToString(" · ")
                        )
                    }
                    IconButton(onClick = { pending = Pending.ConfirmDelete(credential) }, enabled = !busy) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.fido_delete))
                    }
                }
            }
            SettingsNote(stringResource(R.string.fido_passkeys_note))
            OutlinedButton(onClick = { pending = Pending.ConfirmImport }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.fido_import))
            }
        }
    }

    SettingsSection(stringResource(R.string.fido_pin))
    (status as? VaultStatus.Ready)?.let { PinStatusNote(it) }
    SettingsNote(stringResource(R.string.fido_pin_note))
    ChoiceSetting(
        title = stringResource(R.string.fido_verification),
        options = listOf(
            FidoVerification.PHONE to stringResource(R.string.fido_verification_phone),
            FidoVerification.PIN to stringResource(R.string.fido_verification_pin)
        ),
        selected = settings.verification,
        onSelect = { settings.verification = it },
        summary = stringResource(R.string.fido_verification_summary)
    )

    SettingsSection(stringResource(R.string.fido_backup))
    SettingsNote(stringResource(R.string.fido_backup_note))
    if ((status as? VaultStatus.Ready)?.backedUp == false) SettingsNote(stringResource(R.string.fido_backup_needed), warning = true)
    OutlinedButton(onClick = { afterVerification(exportTitle) { pending = Pending.ExportPassphrase } }, enabled = !busy && status is VaultStatus.Ready,
        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fido_backup_export)) }
    OutlinedButton(onClick = { pending = Pending.ConfirmRestore }, enabled = !busy && status != VaultStatus.Loading,
        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fido_backup_restore)) }

    SettingsSection(stringResource(R.string.fido_reset))
    SettingsNote(stringResource(R.string.fido_reset_note))
    OutlinedButton(onClick = { pending = Pending.ConfirmReset }, enabled = !busy && status != VaultStatus.Loading,
        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fido_reset)) }

    if (busy) WorkingDialog()
    message?.let { MessageDialog(stringResource(it.res, *it.args.toTypedArray())) { message = null } }

    when (val current = pending) {
        null -> {}
        Pending.ExportPassphrase -> PassphraseDialog(
            title = stringResource(R.string.fido_backup_export),
            confirm = true,
            onDismiss = { pending = null },
            onConfirm = { passphrase ->
                pending = null
                exportPassphrase = passphrase
                exportLauncher.launch(EXPORT_FILE_PREFIX + SimpleDateFormat(EXPORT_FILE_DATE, Locale.ROOT).format(Date()) + EXPORT_FILE_SUFFIX)
            }
        )
        Pending.ConfirmRestore -> ConfirmDialog(
            title = stringResource(R.string.fido_backup_restore),
            text = stringResource(R.string.fido_restore_confirm),
            onDismiss = { pending = null },
            onConfirm = {
                pending = null
                afterVerification(restoreTitle) { restoreLauncher.launch(arrayOf("*/*")) }
            }
        )
        is Pending.RestorePassphrase -> PassphraseDialog(
            title = stringResource(R.string.fido_backup_restore),
            confirm = false,
            onDismiss = { pending = null },
            onConfirm = { passphrase ->
                pending = null
                launchVaultOperation {
                    try {
                        val backup = context.contentResolver.readLimited(current.uri, MAX_BACKUP_BYTES) { BackupException(BackupException.Reason.FORMAT) }
                        vault.importBackup(backup, passphrase)
                        UiMessage(R.string.fido_backup_restored)
                    } finally {
                        passphrase.fill(' ')
                    }
                }
            }
        )
        Pending.ConfirmImport -> ConfirmDialog(
            title = stringResource(R.string.fido_import),
            text = stringResource(R.string.fido_import_confirm),
            onDismiss = { pending = null },
            onConfirm = {
                pending = null
                importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
        )
        Pending.ConfirmReset -> ConfirmDialog(
            title = stringResource(R.string.fido_reset),
            text = stringResource(R.string.fido_reset_confirm),
            onDismiss = { pending = null },
            onConfirm = {
                pending = null
                afterVerification(resetTitle) {
                    launchVaultOperation {
                        vault.reset()
                        UiMessage(R.string.fido_reset_done)
                    }
                }
            }
        )
        is Pending.ConfirmDelete -> ConfirmDialog(
            title = stringResource(R.string.fido_delete),
            text = stringResource(
                R.string.fido_delete_confirm,
                listOf(current.credential.title(), current.credential.userName).filter { it.isNotEmpty() }.joinToString(" · ")
            ),
            onDismiss = { pending = null },
            onConfirm = {
                pending = null
                launchVaultOperation {
                    vault.deleteResident(current.credential.id)
                    UiMessage(R.string.fido_passkey_deleted)
                }
            }
        )
    }
}

@Composable
private fun ResidentCredential.title(): String = when {
    rpId == SSH_RP_ID -> stringResource(R.string.fido_ssh)
    rpId.startsWith(SSH_RP_ID) -> stringResource(R.string.fido_ssh) + " · " + rpId.removePrefix(SSH_RP_ID)
    else -> rpId
}

@Composable
private fun WorkingDialog() {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.CardPadding)) {
                CircularProgressIndicator()
                Text(stringResource(R.string.fido_working))
            }
        },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    )
}

@Composable
private fun MessageDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.fido_ok)) } }
    )
}

@Composable
private fun ConfirmDialog(title: String, text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.fido_continue)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.fido_cancel)) } }
    )
}

@Composable
private fun PassphraseDialog(title: String, confirm: Boolean, onDismiss: () -> Unit, onConfirm: (CharArray) -> Unit) {
    val first = rememberTextFieldState()
    val second = rememberTextFieldState()
    val longEnough = first.text.length >= MIN_PASSPHRASE_LENGTH || !confirm
    val matches = !confirm || first.text.contentEquals(second.text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (confirm) SettingsNote(stringResource(R.string.fido_passphrase_note, MIN_PASSPHRASE_LENGTH))
                PassphraseField(stringResource(R.string.fido_passphrase), first, isError = first.text.isNotEmpty() && !longEnough)
                if (confirm) PassphraseField(stringResource(R.string.fido_passphrase_repeat), second, isError = second.text.isNotEmpty() && !matches)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val passphrase = CharArray(first.text.length) { first.text[it] }
                    first.clearText()
                    second.clearText()
                    onConfirm(passphrase)
                },
                enabled = first.text.isNotEmpty() && longEnough && matches
            ) {
                Text(stringResource(R.string.fido_continue))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.fido_cancel)) } }
    )
}

@Composable
private fun PassphraseField(label: String, state: TextFieldState, isError: Boolean) {
    OutlinedSecureTextField(
        state = state,
        label = { Text(label) },
        isError = isError,
        modifier = Modifier.fillMaxWidth()
    )
}
