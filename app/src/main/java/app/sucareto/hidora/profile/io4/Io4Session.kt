package app.sucareto.hidora.profile.io4

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.sucareto.hidora.core.profile.ProfileSession
import app.sucareto.hidora.profile.io4.ui.Io4Callbacks
import app.sucareto.hidora.profile.io4.ui.Io4Screen
import app.sucareto.hidora.profile.io4.ui.Io4UiState
import app.sucareto.hidora.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class Io4Session(private val output: Io4Output, private val settings: Io4Settings) : ProfileSession {
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var outputs by mutableStateOf(Io4Outputs())
    private var systemStatus by mutableIntStateOf(Io4Report.STATUS_POWER_ON)
    private var coins by mutableIntStateOf(0)
    private var airBeams by mutableStateOf(emptySet<Int>())
    private var lever by mutableFloatStateOf(0f)
    @Volatile private var game = settings.game
    private val readLever = { lever }
    private val readAirBeams = { airBeams }

    init {
        writeScope.launch { stream() }
        writeScope.launch { followGame() }
        readScope.launch { watchCommands() }
    }

    @Composable
    override fun Content(onLeave: () -> Unit) {
        val shown = settings.game
        Io4Screen(
            game = shown,
            state = Io4UiState(
                outputs = outputs,
                systemStatus = systemStatus,
                coins = coins,
                coinBlocked = shown.layout.coinBlocked(outputs),
                haptics = settings.haptics,
                maimaiPlayers = settings.maimaiPlayers,
                leverMode = settings.leverMode,
                lever = readLever,
                airBeams = readAirBeams
            ),
            callbacks = Io4Callbacks(
                onSwitch = { switch, down -> writeScope.launch { output.setSwitch(switch, down) } },
                onCoin = ::insertCoin,
                onAir = { airBeams = it },
                onLever = { lever = it },
                onLeave = onLeave
            )
        )
    }

    override fun releaseInputs() {
        airBeams = emptySet()
        output.releaseAll()
        writeScope.launch { output.releaseAll() }
    }

    override fun close() {
        readScope.cancel()
        writeScope.cancel()
        output.releaseAll()
    }

    private suspend fun followGame() {
        snapshotFlow { settings.game }.collect { next ->
            if (next == game) return@collect
            game = next
            airBeams = emptySet()
            lever = 0f
            output.configure(next.layout)
        }
    }

    private fun insertCoin() {
        if (game.layout.coinBlocked(outputs)) return
        coins = (coins + 1) and Io4Report.COIN_COUNTER_MASK
        writeScope.launch { output.insertCoin() }
    }

    private suspend fun CoroutineScope.stream() {
        output.configure(game.layout)
        var failures = 0
        while (isActive) {
            when (game) {
                Io4Game.CHUNITHM -> output.setGroup(ChunithmLayout.BEAMS, ChunithmLayout.blocked(airBeams))
                Io4Game.ONGEKI -> output.setAdc(OngekiLayout.LEVER_CHANNEL, OngekiLayout.leverAdc(lever))
                Io4Game.MAIMAI -> {}
            }
            failures = if (output.writeCurrent().isSuccess) 0 else failures + 1
            delay(if (failures >= FAILURES_BEFORE_IDLE) IDLE_INTERVAL_MS else STREAM_INTERVAL_MS)
        }
    }

    private suspend fun CoroutineScope.watchCommands() {
        val buffer = ByteArray(Io4Report.REPORT_LENGTH)
        while (isActive) {
            val n = output.read(buffer).getOrElse { return }
            if (n > 0) {
                handleCommand(buffer, n)
                continue
            }
            if (output.awaitReadable(READ_POLL_TIMEOUT_MS).isFailure) return
        }
    }

    private fun handleCommand(report: ByteArray, length: Int) {
        if (length <= Io4Report.OFFSET_COMMAND || (report[0].toInt() and 0xFF) != Io4Report.OUTPUT_REPORT_ID) {
            AppLog.i(TAG) { "ignored output report of $length bytes" }
            return
        }
        val payload = Io4Report.OFFSET_PAYLOAD
        fun payloadOf(size: Int): ByteArray? =
            if (length >= payload + size) report.copyOfRange(payload, payload + size)
            else null.also { AppLog.i(TAG) { "short output report of $length bytes" } }
        when (val command = report[Io4Report.OFFSET_COMMAND].toInt() and 0xFF) {
            Io4Report.CMD_SET_COMM_TIMEOUT, Io4Report.CMD_SET_SAMPLING_COUNT -> updateSystemStatus(Io4Report.STATUS_CONFIGURED)
            Io4Report.CMD_CLEAR_BOARD_STATUS -> updateSystemStatus(Io4Report.STATUS_CLEARED)
            Io4Report.CMD_SET_GENERAL_OUTPUT -> payloadOf(Io4Report.GPIO_BYTES)?.let { outputs = outputs.withGpio(it) }
            Io4Report.CMD_SET_UNIQUE_OUTPUT -> payloadOf(Io4Report.UNIQUE_BYTES)?.let { outputs = outputs.withUnique(it) }
            else -> AppLog.i(TAG) { "unhandled command 0x%02x".format(command) }
        }
    }

    private fun updateSystemStatus(status: Int) {
        AppLog.i(TAG) { "system status 0x%02x".format(status) }
        output.setSystemStatus(status)
        systemStatus = status
    }

    private companion object {
        const val TAG = "Io4Session"
        const val STREAM_INTERVAL_MS = 4L
        const val FAILURES_BEFORE_IDLE = 3
        const val IDLE_INTERVAL_MS = 200L
        const val READ_POLL_TIMEOUT_MS = 1000
    }
}
