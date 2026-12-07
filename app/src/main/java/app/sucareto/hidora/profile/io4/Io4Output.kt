package app.sucareto.hidora.profile.io4

import app.sucareto.hidora.core.hid.HidEndpoint

class Io4Output(private val endpoint: HidEndpoint) {
    private val lock = Any()
    private var switches: List<Io4Switch> = emptyList()
    private val pressed = mutableSetOf<Io4Switch>()
    private val adcs = IntArray(Io4Report.ADC_CHANNELS)
    private var coins = 0
    private var systemStatus = Io4Report.STATUS_POWER_ON

    fun configure(layout: Io4GameLayout): Result<Unit> = synchronized(lock) {
        switches = layout.switches
        pressed.clear()
        layout.initialAdcs().copyInto(adcs)
        writeLocked()
    }

    fun setSwitch(switch: Io4Switch, down: Boolean): Result<Unit> = synchronized(lock) {
        if (down) pressed += switch else pressed -= switch
        writeLocked()
    }

    fun setGroup(group: Collection<Io4Switch>, active: Set<Io4Switch>) = synchronized(lock) {
        pressed -= group.toSet()
        pressed += active
    }

    fun setAdc(channel: Int, value: Int) = synchronized(lock) { adcs[channel] = value }

    fun insertCoin(): Result<Unit> = synchronized(lock) {
        coins = (coins + 1) and Io4Report.COIN_COUNTER_MASK
        writeLocked()
    }

    fun setSystemStatus(status: Int) = synchronized(lock) { systemStatus = status }

    fun writeCurrent(): Result<Unit> = synchronized(lock) { writeLocked() }

    fun releaseAll(): Result<Unit> = synchronized(lock) {
        pressed.clear()
        writeLocked()
    }

    fun read(buffer: ByteArray): Result<Int> = endpoint.read(buffer)

    fun awaitReadable(timeoutMs: Int): Result<Boolean> = endpoint.awaitReadable(timeoutMs)

    private fun writeLocked(): Result<Unit> =
        endpoint.write(Io4Report.build(Io4Report.switchWords(switches, pressed), adcs, coins, systemStatus))
}
