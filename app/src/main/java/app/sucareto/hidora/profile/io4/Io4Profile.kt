package app.sucareto.hidora.profile.io4

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.sucareto.hidora.R
import app.sucareto.hidora.core.gadget.GadgetSpec
import app.sucareto.hidora.core.gadget.HidFunctionSpec
import app.sucareto.hidora.core.profile.DeviceIo
import app.sucareto.hidora.core.profile.GadgetProfile
import app.sucareto.hidora.core.profile.ProfileSession
import app.sucareto.hidora.core.profile.UsbIdentity
import app.sucareto.hidora.profile.usbIdentity

object Io4Profile : GadgetProfile {
    const val FUNCTION_IO4 = "io4"
    private val IDENTITY = UsbIdentity("default", product = Io4Report.PRODUCT, noteRes = R.string.usb_identity_io4_note,
        customManufacturer = true)

    override val id = "io4"
    override val titleRes = R.string.device_row_io4
    override val gadgetName = "IO4"
    override val settingsAffectUsb = false
    override val immersiveLandscape = true
    override val hasSettings = true
    override val usbIdentities = listOf(IDENTITY)

    override fun spec(context: Context): GadgetSpec = GadgetSpec(
        name = gadgetName,
        usb = usbIdentity(context, IDENTITY).deviceInfo(),
        functions = listOf(
            HidFunctionSpec(FUNCTION_IO4, protocol = 0, subclass = 0,
                reportLength = Io4Report.REPORT_LENGTH, reportDescriptor = Io4Report.DESCRIPTOR)
        )
    )

    override fun createSession(context: Context, spec: GadgetSpec, io: DeviceIo): ProfileSession =
        Io4Session(Io4Output(io.hid[FUNCTION_IO4]), Io4Settings.get(context))

    @Composable
    override fun Settings() = Io4SettingsContent(Io4Settings.get(LocalContext.current))
}
