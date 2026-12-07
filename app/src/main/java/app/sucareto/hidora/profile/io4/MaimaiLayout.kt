package app.sucareto.hidora.profile.io4

object MaimaiLayout : Io4GameLayout {
    const val PLAYERS = 2
    const val BUTTONS = 8

    private val SELECT_BITS = intArrayOf(1, 4)
    private val BUTTON_BITS = intArrayOf(2, 3, 0, 15, 14, 13, 12, 11)

    private const val GPIO_LAMPS = 0
    private const val GPIO_CAMERA = 1
    private const val GPIO_COIN_BLOCKER_N = 0x40
    private val GPIO_QR = intArrayOf(0x20, 0x04)
    private const val GPIO_CAMERA_RING = 0x80
    private const val GPIO_CAMERA_REC = 0x40
    private const val UNIQUE_RED = 2
    private const val UNIQUE_GREEN = 4
    private const val UNIQUE_BLUE = 6

    fun button(player: Int, number: Int) = Io4Switch(player, BUTTON_BITS[number - 1], activeLow = true)

    fun select(player: Int) = Io4Switch(player, SELECT_BITS[player])

    override val switches: List<Io4Switch> = Io4System.SWITCHES +
        (0 until PLAYERS).flatMap { player -> (1..BUTTONS).map { button(player, it) } + select(player) }

    override fun coinBlocked(outputs: Io4Outputs): Boolean = outputs.gpioReceived && !outputs.gpioBit(GPIO_LAMPS, GPIO_COIN_BLOCKER_N)

    fun qrLamp(outputs: Io4Outputs, player: Int): Boolean = outputs.gpioBit(GPIO_LAMPS, GPIO_QR[player])

    fun cameraRing(outputs: Io4Outputs): Boolean = outputs.gpioBit(GPIO_CAMERA, GPIO_CAMERA_RING)

    fun cameraRec(outputs: Io4Outputs): Boolean = outputs.gpioBit(GPIO_CAMERA, GPIO_CAMERA_REC)

    fun billboard(outputs: Io4Outputs, player: Int): Int =
        (outputs.uniqueByte(UNIQUE_RED + player) shl 16) or
            (outputs.uniqueByte(UNIQUE_GREEN + player) shl 8) or
            outputs.uniqueByte(UNIQUE_BLUE + player)
}
