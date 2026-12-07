package app.sucareto.hidora.profile.io4

import androidx.compose.runtime.Immutable

@Immutable
class Io4Outputs(
    private val gpio: ByteArray = ByteArray(Io4Report.GPIO_BYTES),
    private val unique: ByteArray = ByteArray(Io4Report.UNIQUE_BYTES),
    val gpioReceived: Boolean = false
) {
    fun gpioByte(index: Int): Int = gpio[index].toInt() and 0xFF

    fun gpioBit(index: Int, mask: Int): Boolean = (gpioByte(index) and mask) != 0

    fun uniqueByte(index: Int): Int = unique[index].toInt() and 0xFF

    fun withGpio(bytes: ByteArray): Io4Outputs =
        if (gpioReceived && bytes.contentEquals(gpio)) this else Io4Outputs(bytes.copyOf(), unique, gpioReceived = true)

    fun withUnique(bytes: ByteArray): Io4Outputs =
        if (bytes.contentEquals(unique)) this else Io4Outputs(gpio, bytes.copyOf(), gpioReceived)
}
