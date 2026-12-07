package app.sucareto.hidora.profile.io4

import kotlin.math.roundToInt

object OngekiLayout : Io4GameLayout {
    const val SIDES = 2
    const val BUTTONS = 3
    const val LEVER_CHANNEL = 0
    private const val LEVER_CENTER = 0x7FFF
    private const val LEVER_SPAN = 0x5000
    private const val GPIO_TOP_SHIFT = 24
    private val LED_COLORS = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF)

    private val BUTTON_WORDS = arrayOf(intArrayOf(0, 0, 0), intArrayOf(0, 1, 0))
    private val BUTTON_BITS = arrayOf(intArrayOf(0, 5, 4), intArrayOf(1, 0, 15))
    private val MENU_WORDS = intArrayOf(1, 0)
    private val MENU_BITS = intArrayOf(14, 13)
    private val SIDE_WORDS = intArrayOf(1, 0)
    private val SIDE_BITS = intArrayOf(15, 14)

    private val BUTTON_SWITCHES = List(SIDES) { side -> List(BUTTONS) { Io4Switch(BUTTON_WORDS[side][it], BUTTON_BITS[side][it]) } }
    private val MENU_SWITCHES = List(SIDES) { Io4Switch(MENU_WORDS[it], MENU_BITS[it]) }
    private val SIDE_SWITCHES = List(SIDES) { Io4Switch(SIDE_WORDS[it], SIDE_BITS[it], activeLow = true) }

    private val LED_BITS = arrayOf(
        arrayOf(intArrayOf(31, 28, 30), intArrayOf(27, 29, 26), intArrayOf(25, 24, 23)),
        arrayOf(intArrayOf(22, 21, 20), intArrayOf(19, 18, 17), intArrayOf(16, 15, 14))
    )

    fun button(side: Int, index: Int) = BUTTON_SWITCHES[side][index]

    fun menu(side: Int) = MENU_SWITCHES[side]

    fun sideButton(side: Int) = SIDE_SWITCHES[side]

    override val switches: List<Io4Switch> =
        Io4System.SWITCHES + BUTTON_SWITCHES.flatten() + MENU_SWITCHES + SIDE_SWITCHES

    override fun initialAdcs(): IntArray = IntArray(Io4Report.ADC_CHANNELS).also { it[LEVER_CHANNEL] = leverAdc(0f) }

    fun leverAdc(position: Float): Int = LEVER_CENTER - (position.coerceIn(-1f, 1f) * LEVER_SPAN).roundToInt()

    fun buttonLight(outputs: Io4Outputs, side: Int, index: Int): Int? {
        if (!outputs.gpioReceived) return null
        val bits = (0 until Io4Report.GPIO_BYTES).fold(0) { acc, i -> acc or (outputs.gpioByte(i) shl (GPIO_TOP_SHIFT - Byte.SIZE_BITS * i)) }
        return LED_BITS[side][index].foldIndexed(0) { channel, rgb, bit -> if ((bits ushr bit) and 1 != 0) rgb or LED_COLORS[channel] else rgb }
    }
}
