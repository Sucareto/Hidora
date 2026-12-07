package app.sucareto.hidora.profile.io4

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.sucareto.hidora.R
import app.sucareto.hidora.core.profile.PrefsStore
import app.sucareto.hidora.ui.settings.ChoiceSetting
import app.sucareto.hidora.ui.settings.SettingsNote
import app.sucareto.hidora.ui.settings.SwitchSetting

enum class MaimaiPlayers { BOTH, P1, P2 }

enum class LeverMode { ABSOLUTE, RELATIVE }

class Io4Settings private constructor(context: Context) : PrefsStore(context, "io4_settings") {
    var game by enum("game", Io4Game.MAIMAI)
    var haptics by boolean("haptics", true)
    var maimaiPlayers by enum("maimai_players", MaimaiPlayers.BOTH)
    var leverMode by enum("lever_mode", LeverMode.ABSOLUTE)

    companion object {
        @Volatile private var instance: Io4Settings? = null

        fun get(context: Context): Io4Settings =
            instance ?: synchronized(this) { instance ?: Io4Settings(context).also { instance = it } }
    }
}

@Composable
fun Io4SettingsContent(settings: Io4Settings) {
    ChoiceSetting(
        title = stringResource(R.string.settings_io4_game),
        options = listOf(
            Io4Game.MAIMAI to stringResource(R.string.io4_game_maimai),
            Io4Game.CHUNITHM to stringResource(R.string.io4_game_chunithm),
            Io4Game.ONGEKI to stringResource(R.string.io4_game_ongeki)
        ),
        selected = settings.game,
        onSelect = { settings.game = it },
        summary = stringResource(R.string.settings_io4_game_summary)
    )
    when (settings.game) {
        Io4Game.MAIMAI -> ChoiceSetting(
            title = stringResource(R.string.settings_io4_players),
            options = listOf(
                MaimaiPlayers.BOTH to stringResource(R.string.settings_io4_players_both),
                MaimaiPlayers.P1 to stringResource(R.string.io4_player, 1),
                MaimaiPlayers.P2 to stringResource(R.string.io4_player, 2)
            ),
            selected = settings.maimaiPlayers,
            onSelect = { settings.maimaiPlayers = it }
        )
        Io4Game.CHUNITHM -> SettingsNote(stringResource(R.string.io4_chunithm_note))
        Io4Game.ONGEKI -> ChoiceSetting(
            title = stringResource(R.string.settings_io4_lever),
            options = listOf(
                LeverMode.ABSOLUTE to stringResource(R.string.settings_io4_lever_absolute),
                LeverMode.RELATIVE to stringResource(R.string.settings_io4_lever_relative)
            ),
            selected = settings.leverMode,
            onSelect = { settings.leverMode = it },
            summary = stringResource(R.string.settings_io4_lever_summary)
        )
    }
    SwitchSetting(
        title = stringResource(R.string.settings_key_haptics),
        checked = settings.haptics,
        onCheckedChange = { settings.haptics = it }
    )
}
