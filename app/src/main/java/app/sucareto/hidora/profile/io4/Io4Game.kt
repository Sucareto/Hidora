package app.sucareto.hidora.profile.io4

interface Io4GameLayout {
    val switches: List<Io4Switch>

    fun initialAdcs(): IntArray = IntArray(Io4Report.ADC_CHANNELS)

    fun coinBlocked(outputs: Io4Outputs): Boolean = false
}

enum class Io4Game(val layout: Io4GameLayout) {
    MAIMAI(MaimaiLayout),
    CHUNITHM(ChunithmLayout),
    ONGEKI(OngekiLayout)
}

object Io4System {
    private const val WORD_SYSTEM = 0
    private const val BIT_TEST = 9
    private const val BIT_SERVICE = 6

    val TEST = Io4Switch(WORD_SYSTEM, BIT_TEST)
    val SERVICE = Io4Switch(WORD_SYSTEM, BIT_SERVICE)
    val SWITCHES = listOf(TEST, SERVICE)
}
