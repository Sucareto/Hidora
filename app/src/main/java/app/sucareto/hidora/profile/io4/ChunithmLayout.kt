package app.sucareto.hidora.profile.io4

object ChunithmLayout : Io4GameLayout {
    const val BEAM_COUNT = 6

    private val BEAM_WORDS = intArrayOf(0, 1, 0, 1, 0, 1)
    private val BEAM_BITS = intArrayOf(13, 13, 12, 12, 11, 11)

    val BEAMS: List<Io4Switch> = List(BEAM_COUNT) { Io4Switch(BEAM_WORDS[it], BEAM_BITS[it], activeLow = true) }

    override val switches: List<Io4Switch> = Io4System.SWITCHES + BEAMS

    fun blocked(beams: Set<Int>): Set<Io4Switch> = beams.mapNotNull { BEAMS.getOrNull(it) }.toSet()
}
