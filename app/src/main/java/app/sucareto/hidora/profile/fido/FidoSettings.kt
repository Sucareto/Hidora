package app.sucareto.hidora.profile.fido

import android.content.Context
import app.sucareto.hidora.core.profile.PrefsStore

enum class FidoVerification { PHONE, PIN }

class FidoSettings private constructor(context: Context) : PrefsStore(context, "fido_settings") {
    var verification by enum("verification", FidoVerification.PHONE)

    companion object {
        @Volatile private var instance: FidoSettings? = null

        fun get(context: Context): FidoSettings =
            instance ?: synchronized(this) { instance ?: FidoSettings(context).also { instance = it } }
    }
}
