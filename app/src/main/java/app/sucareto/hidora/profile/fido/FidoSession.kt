package app.sucareto.hidora.profile.fido

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import app.sucareto.hidora.core.hid.HidEndpoint
import app.sucareto.hidora.core.profile.ProfileSession
import app.sucareto.hidora.profile.fido.ui.FidoEvent
import app.sucareto.hidora.profile.fido.ui.FidoPromptDialog
import app.sucareto.hidora.profile.fido.ui.FidoScreen
import app.sucareto.hidora.profile.fido.ui.QuickModeState
import app.sucareto.hidora.util.AppLog
import java.nio.ByteBuffer
import java.security.SecureRandom
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class FidoPrompt(val request: PresenceRequest, private val result: CompletableDeferred<PresenceResult>) {
    fun complete(value: PresenceResult) {
        result.complete(value)
    }
}

class FidoSession(context: Context, private val endpoint: HidEndpoint, private val preview: Boolean) :
    ProfileSession, PresenceGate, FidoEventSink {
    private class Transaction(val channel: Int) {
        var job: Job? = null
        @Volatile var cancelled = false
    }

    private val appContext = context.applicationContext
    private val vault = FidoVault.get(appContext)
    private val settings = FidoSettings.get(appContext)
    private val userVerification = object : UserVerification {
        override val offered get() = settings.verification == FidoVerification.PHONE
        override val available get() = canVerifyUser(appContext)
    }
    private val ctap = Ctap2(vault, userVerification, this, this, firmwareVersion(appContext))
    private val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lock = Any()
    private val writeLock = Any()
    private val random = SecureRandom()
    private val assembler = CtapHid.Assembler()
    private val channels = mutableSetOf<Int>()
    private var transaction: Transaction? = null

    private var prompt by mutableStateOf<FidoPrompt?>(null)
    private var events by mutableStateOf(emptyList<FidoEvent>())
    private var winkAt by mutableLongStateOf(0L)
    private var quickModeUntil by mutableLongStateOf(0L)

    private val systemEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> {
                    if (intent.action == Intent.ACTION_POWER_DISCONNECTED) prompt?.complete(PresenceResult.CANCELLED)
                    workScope.launch { ctap.powerUp() }
                }
                Intent.ACTION_SCREEN_OFF -> stopQuickMode()
            }
        }
    }

    private val vaultReplaced: () -> Unit = { workScope.launch { ctap.vaultReplaced() } }

    init {
        workScope.launch { vault.load() }
        vault.addReplacedListener(vaultReplaced)
        if (!preview) {
            readScope.launch { readLoop() }
            ContextCompat.registerReceiver(
                appContext,
                systemEvents,
                IntentFilter().apply {
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                    addAction(Intent.ACTION_SCREEN_OFF)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    @Composable
    override fun Content(onLeave: () -> Unit) {
        FidoScreen(
            status = vault.status,
            events = events,
            winkAt = winkAt,
            quickMode = if (!preview) QuickModeState(quickModeUntil, ::startQuickMode, ::stopQuickMode) else null,
            onLeave = onLeave
        )
    }

    override fun releaseInputs() = stopQuickMode()

    @Composable
    override fun Overlay() {
        prompt?.let { FidoPromptDialog(it) }
    }

    override fun close() {
        vault.removeReplacedListener(vaultReplaced)
        if (!preview) {
            val _ = runCatching { appContext.unregisterReceiver(systemEvents) }
        }
        stopQuickMode()
        prompt?.complete(PresenceResult.CANCELLED)
        readScope.cancel()
        workScope.cancel()
    }

    override suspend fun confirm(request: PresenceRequest): PresenceResult {
        if (transactionCancelled()) return PresenceResult.CANCELLED
        quickApproval(request)?.let {
            vibrate()
            return it
        }
        val result = CompletableDeferred<PresenceResult>()
        val active = FidoPrompt(request, result)
        prompt = active
        if (transactionCancelled()) active.complete(PresenceResult.CANCELLED) else vibrate()
        try {
            return withTimeoutOrNull(PRESENCE_TIMEOUT_MS) { result.await() } ?: PresenceResult.TIMEOUT
        } finally {
            if (prompt === active) prompt = null
        }
    }

    private fun transactionCancelled(): Boolean = synchronized(lock) { transaction?.cancelled == true }

    override fun record(type: FidoEventType, detail: String?) {
        val now = System.currentTimeMillis()
        val latest = events.firstOrNull()
        val repeated = type == FidoEventType.SILENT_SIGN_IN && latest != null && latest.type == type &&
            latest.detail == detail && now - latest.time < SILENT_EVENT_MERGE_MS
        events = (listOf(FidoEvent(now, type, detail)) + if (repeated) events.drop(1) else events).take(MAX_EVENTS)
    }

    private fun startQuickMode() {
        quickModeUntil = SystemClock.elapsedRealtime() + FIDO_QUICK_MODE_MS
    }

    private fun stopQuickMode() {
        quickModeUntil = 0L
    }

    private fun quickApproval(request: PresenceRequest): PresenceResult? {
        if (request.action == PresenceAction.RESET) return null
        if (SystemClock.elapsedRealtime() >= quickModeUntil) return null
        val interactive = appContext.getSystemService(PowerManager::class.java)?.isInteractive == true
        val locked = appContext.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false
        if (!interactive || locked) return null
        return if (request.verifyUser) PresenceResult.VERIFIED else PresenceResult.APPROVED
    }

    private fun vibrate() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            appContext.getSystemService(Vibrator::class.java)
        }
        vibrator?.vibrate(VibrationEffect.createOneShot(PROMPT_VIBRATION_MS, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private suspend fun CoroutineScope.readLoop() {
        val buffer = ByteArray(CtapHid.PACKET_SIZE)
        while (isActive) {
            val n = endpoint.read(buffer).getOrElse { return }
            if (n > 0) {
                onPacket(buffer.copyOf(n))
                continue
            }
            val assembling = assembler.isAssembling
            if (assembling && SystemClock.elapsedRealtime() - assembler.lastPacketAt > MESSAGE_TIMEOUT_MS) {
                val channel = assembler.currentChannel
                assembler.reset()
                sendError(channel, CtapHid.ERR_MSG_TIMEOUT)
            }
            if (endpoint.awaitReadable(if (assembling) ASSEMBLY_POLL_MS else IDLE_POLL_MS).isFailure) return
        }
    }

    private fun onPacket(packet: ByteArray) {
        val result = assembler.accept(packet, SystemClock.elapsedRealtime())
        when (result) {
            is CtapHid.Assembler.Result.Complete -> dispatch(result.message)
            is CtapHid.Assembler.Result.Error -> sendError(result.channel, result.code)
            is CtapHid.Assembler.Result.Busy -> sendError(result.channel, CtapHid.ERR_CHANNEL_BUSY)
            CtapHid.Assembler.Result.Pending, CtapHid.Assembler.Result.Ignored -> {}
        }
    }

    private fun dispatch(message: CtapHidMessage) {
        val channel = message.channel
        if (message.command == CtapHid.CMD_INIT) {
            init(message)
            return
        }
        if (channel == 0 || channel == CtapHid.BROADCAST_CHANNEL || synchronized(lock) { channel !in channels }) {
            sendError(channel, CtapHid.ERR_INVALID_CHANNEL)
            return
        }
        if (message.command == CtapHid.CMD_CANCEL) {
            val current = synchronized(lock) { transaction?.takeIf { it.channel == channel } }
            if (current != null) {
                current.cancelled = true
                prompt?.complete(PresenceResult.CANCELLED)
            }
            return
        }
        if (synchronized(lock) { transaction != null }) {
            sendError(channel, CtapHid.ERR_CHANNEL_BUSY)
            return
        }
        when (message.command) {
            CtapHid.CMD_PING -> send(channel, CtapHid.CMD_PING, message.payload)
            CtapHid.CMD_WINK -> {
                winkAt = System.currentTimeMillis()
                send(channel, CtapHid.CMD_WINK, ByteArray(0))
            }
            CtapHid.CMD_CBOR -> if (message.payload.isEmpty()) sendError(channel, CtapHid.ERR_INVALID_LEN) else process(channel, message.payload)
            else -> sendError(channel, CtapHid.ERR_INVALID_CMD)
        }
    }

    private fun init(message: CtapHidMessage) {
        if (message.payload.size != CtapHid.INIT_NONCE_BYTES) {
            sendError(message.channel, CtapHid.ERR_INVALID_LEN)
            return
        }
        if (message.channel == 0) {
            sendError(message.channel, CtapHid.ERR_INVALID_CHANNEL)
            return
        }
        val assigned = synchronized(lock) {
            if (message.channel == CtapHid.BROADCAST_CHANNEL) {
                var next: Int
                do next = random.nextInt() while (next == 0 || next == CtapHid.BROADCAST_CHANNEL || next in channels)
                if (channels.size >= MAX_CHANNELS) channels.remove(channels.first())
                channels += next
                next
            } else {
                channels += message.channel
                transaction?.takeIf { it.channel == message.channel }?.let { abort(it) }
                message.channel
            }
        }
        val response = ByteBuffer.allocate(CtapHid.INIT_RESPONSE_BYTES)
            .put(message.payload)
            .putInt(assigned)
            .put(CtapHid.PROTOCOL_VERSION.toByte())
            .put(CtapHid.DEVICE_VERSION_MAJOR.toByte())
            .put(CtapHid.DEVICE_VERSION_MINOR.toByte())
            .put(CtapHid.DEVICE_VERSION_BUILD.toByte())
            .put((CtapHid.CAPABILITY_WINK or CtapHid.CAPABILITY_CBOR or CtapHid.CAPABILITY_NMSG).toByte())
            .array()
        send(message.channel, CtapHid.CMD_INIT, response)
    }

    private fun abort(current: Transaction) {
        transaction = null
        current.job?.cancel()
    }

    private fun process(channel: Int, request: ByteArray) {
        val current = Transaction(channel)
        synchronized(lock) { transaction = current }
        current.job = workScope.launch {
            val keepalive = readScope.launch {
                while (isActive) {
                    delay(KEEPALIVE_INTERVAL_MS)
                    val status = if (prompt != null) CtapHid.KEEPALIVE_UP_NEEDED else CtapHid.KEEPALIVE_PROCESSING
                    send(channel, CtapHid.CMD_KEEPALIVE, byteArrayOf(status.toByte()))
                }
            }
            val response = try {
                ctap.handle(request).let { response ->
                    if (response.size <= CtapHid.MAX_MESSAGE_SIZE) response
                    else byteArrayOf(CtapStatus.OTHER.toByte()).also { AppLog.w(TAG, "response too large: ${response.size}") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "ctap request failed", e)
                byteArrayOf(CtapStatus.OTHER.toByte())
            } finally {
                keepalive.cancel()
            }
            val stillCurrent = synchronized(lock) {
                (transaction === current).also { if (it) transaction = null }
            }
            if (stillCurrent) send(channel, CtapHid.CMD_CBOR, response)
        }
    }

    private fun sendError(channel: Int, code: Int) = send(channel, CtapHid.CMD_ERROR, byteArrayOf(code.toByte()))

    private fun send(channel: Int, command: Int, payload: ByteArray) {
        synchronized(writeLock) {
            for (packet in CtapHid.packets(channel, command, payload)) {
                if (!writePacket(packet)) return
            }
        }
    }

    private fun writePacket(packet: ByteArray): Boolean {
        val deadline = SystemClock.elapsedRealtime() + PACKET_WRITE_TIMEOUT_MS
        while (true) {
            val error = endpoint.write(packet).exceptionOrNull() ?: return true
            if ((error as? ErrnoException)?.errno != OsConstants.EAGAIN || SystemClock.elapsedRealtime() > deadline) return false
        }
    }

    private companion object {
        const val TAG = "FidoSession"
        const val PRESENCE_TIMEOUT_MS = 30_000L
        const val KEEPALIVE_INTERVAL_MS = 100L
        const val MESSAGE_TIMEOUT_MS = 3000L
        const val ASSEMBLY_POLL_MS = 100
        const val IDLE_POLL_MS = 1000
        const val MAX_CHANNELS = 16
        const val MAX_EVENTS = 8
        const val SILENT_EVENT_MERGE_MS = 60_000L
        const val PROMPT_VIBRATION_MS = 80L
        const val PACKET_WRITE_TIMEOUT_MS = 1000L

        fun firmwareVersion(context: Context): Long {
            val manager = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                manager.getPackageInfo(context.packageName, 0)
            }
            return info.longVersionCode
        }
    }
}

const val FIDO_QUICK_MODE_MS = 5 * 60_000L

const val FIDO_UV_AUTHENTICATORS =
    BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL

fun canVerifyUser(context: Context): Boolean =
    context.getSystemService(BiometricManager::class.java)?.canAuthenticate(FIDO_UV_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

fun verifyUser(context: Context, signal: CancellationSignal, title: String, subtitle: String? = null, onSuccess: () -> Unit) {
    BiometricPrompt.Builder(context)
        .setTitle(title)
        .let { if (subtitle != null) it.setSubtitle(subtitle) else it }
        .setAllowedAuthenticators(FIDO_UV_AUTHENTICATORS)
        .build()
        .authenticate(signal, context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        })
}
