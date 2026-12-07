package app.sucareto.hidora.profile.io4

import app.sucareto.hidora.core.gadget.hidDescriptor

data class Io4Switch(val word: Int, val bit: Int, val activeLow: Boolean = false) {
    val mask: Int get() = 1 shl bit
}

object Io4Report {
    const val REPORT_LENGTH = 64
    const val INPUT_REPORT_ID = 0x01
    const val OUTPUT_REPORT_ID = 0x10
    const val SWITCH_WORDS = 2
    const val COIN_COUNTER_MASK = 0xFF
    const val ADC_CHANNELS = 8
    const val GPIO_BYTES = 3
    const val UNIQUE_BYTES = 8

    private const val OFFSET_ADCS = 1
    private const val OFFSET_COIN0_COUNT = 26
    private const val OFFSET_SWITCHES = 29
    private const val OFFSET_SYSTEM_STATUS = 33

    const val OFFSET_COMMAND = 1
    const val OFFSET_PAYLOAD = 2

    const val CMD_SET_COMM_TIMEOUT = 0x01
    const val CMD_SET_SAMPLING_COUNT = 0x02
    const val CMD_CLEAR_BOARD_STATUS = 0x03
    const val CMD_SET_GENERAL_OUTPUT = 0x04
    const val CMD_SET_UNIQUE_OUTPUT = 0x41

    const val STATUS_POWER_ON = 0x02
    const val STATUS_CONFIGURED = 0x30
    const val STATUS_CLEARED = 0x00

    const val PRODUCT =
        "I/O CONTROL BD;15257;01;90;1831;6679A;00;GOUT=14_ADIN=8,E_ROTIN=4_COININ=2_SWIN=2,E_UQ1=41,6"

    val DESCRIPTOR: ByteArray = hidDescriptor(
        "06 00 ff 0a 01 00 a1 01" +
            "a1 01 85 01 75 08 15 00 26 ff 00 95 3f 09 01 81 02 c0" +
            "a1 01 85 10 75 08 15 00 26 ff 00 95 3f 09 01 91 02 c0" +
            "c0"
    )

    fun switchWords(switches: Collection<Io4Switch>, pressed: Set<Io4Switch>): IntArray {
        val words = IntArray(SWITCH_WORDS)
        for (switch in switches) {
            if ((switch in pressed) != switch.activeLow) words[switch.word] = words[switch.word] or switch.mask
        }
        return words
    }

    fun build(words: IntArray, adcs: IntArray, coins: Int, systemStatus: Int): ByteArray {
        val report = ByteArray(REPORT_LENGTH)
        report[0] = INPUT_REPORT_ID.toByte()
        adcs.forEachIndexed { i, value -> putWord(report, OFFSET_ADCS + i * 2, value) }
        report[OFFSET_COIN0_COUNT] = (coins and COIN_COUNTER_MASK).toByte()
        words.forEachIndexed { i, word -> putWord(report, OFFSET_SWITCHES + i * 2, word) }
        report[OFFSET_SYSTEM_STATUS] = systemStatus.toByte()
        return report
    }

    private fun putWord(report: ByteArray, offset: Int, value: Int) {
        report[offset] = value.toByte()
        report[offset + 1] = (value shr 8).toByte()
    }
}
