package app.sucareto.hidora.profile.fido

import android.content.Context
import androidx.compose.runtime.Composable
import app.sucareto.hidora.R
import app.sucareto.hidora.core.gadget.GadgetSpec
import app.sucareto.hidora.core.gadget.HidFunctionSpec
import app.sucareto.hidora.core.hid.HidEndpoint
import app.sucareto.hidora.core.profile.DeviceIo
import app.sucareto.hidora.core.profile.GadgetProfile
import app.sucareto.hidora.core.profile.ProfileSession
import app.sucareto.hidora.core.profile.UsbIdentity
import app.sucareto.hidora.profile.fido.ui.FidoSettingsContent
import app.sucareto.hidora.profile.usbIdentity

object FidoProfile : GadgetProfile {
    const val FUNCTION_FIDO = "fido"
    private val IDENTITY = UsbIdentity("default", product = "Security Key")

    override val id = "fido"
    override val titleRes = R.string.device_row_fido
    override val gadgetName = "FIDO"
    override val hasSettings = true
    override val settingsAffectUsb = false
    override val usbIdentities = listOf(IDENTITY)

    override fun spec(context: Context): GadgetSpec = GadgetSpec(
        name = gadgetName,
        usb = usbIdentity(context, IDENTITY).deviceInfo(),
        functions = listOf(
            HidFunctionSpec(FUNCTION_FIDO, protocol = 0, subclass = 0,
                reportLength = CtapHid.PACKET_SIZE, reportDescriptor = CtapHid.DESCRIPTOR)
        )
    )

    override fun createSession(context: Context, spec: GadgetSpec, io: DeviceIo): ProfileSession =
        FidoSession(context, io.hid[FUNCTION_FIDO], preview = false)

    override fun createPreviewSession(context: Context): ProfileSession =
        FidoSession(context, HidEndpoint.preview(FUNCTION_FIDO), preview = true)

    @Composable
    override fun Settings() = FidoSettingsContent()
}
