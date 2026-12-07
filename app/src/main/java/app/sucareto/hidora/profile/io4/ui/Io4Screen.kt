package app.sucareto.hidora.profile.io4.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sucareto.hidora.R
import app.sucareto.hidora.profile.io4.Io4Game
import app.sucareto.hidora.profile.io4.Io4Outputs
import app.sucareto.hidora.profile.io4.Io4Switch
import app.sucareto.hidora.profile.io4.Io4System
import app.sucareto.hidora.profile.io4.LeverMode
import app.sucareto.hidora.profile.io4.MaimaiPlayers
import app.sucareto.hidora.ui.components.PressHoldSurface
import app.sucareto.hidora.ui.theme.LocalAppExtraColors

data class Io4UiState(
    val outputs: Io4Outputs,
    val systemStatus: Int,
    val coins: Int,
    val coinBlocked: Boolean,
    val haptics: Boolean,
    val maimaiPlayers: MaimaiPlayers,
    val leverMode: LeverMode,
    val lever: () -> Float,
    val airBeams: () -> Set<Int>
)

data class Io4Callbacks(
    val onSwitch: (switch: Io4Switch, down: Boolean) -> Unit,
    val onCoin: () -> Unit,
    val onAir: (beams: Set<Int>) -> Unit,
    val onLever: (position: Float) -> Unit,
    val onLeave: () -> Unit
)

enum class SystemKey { TEST, SERVICE, COIN }

private const val PRESSED_TINT = 0.4f
private val SystemKeyShape = RoundedCornerShape(8.dp)

@Composable
fun Io4Screen(game: Io4Game, state: Io4UiState, callbacks: Io4Callbacks, modifier: Modifier = Modifier) {
    BackHandler(onBack = callbacks.onLeave)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier = modifier.fillMaxSize().displayCutoutPadding()) {
            when (game) {
                Io4Game.MAIMAI -> MaimaiScreen(state, callbacks)
                Io4Game.CHUNITHM -> ChunithmScreen(state, callbacks)
                Io4Game.ONGEKI -> OngekiScreen(state, callbacks)
            }
        }
    }
}

internal fun Modifier.at(cx: Dp, cy: Dp, width: Dp, height: Dp = width) =
    offset(x = cx - width / 2, y = cy - height / 2).size(width, height)

@Composable
internal fun Io4Key(
    modifier: Modifier,
    label: String,
    haptic: Boolean,
    onPress: () -> Unit,
    onRelease: () -> Unit = {},
    shape: Shape = CircleShape,
    fill: Color? = null,
    icon: (DrawScope.(Color) -> Unit)? = null,
    plain: Boolean = false
) {
    val colors = LocalAppExtraColors.current
    PressHoldSurface(modifier = modifier, haptic = haptic, onPress = onPress, onRelease = onRelease) { pressed ->
        val background = when {
            fill == null -> if (pressed) colors.keyHeld else colors.keyNormal
            pressed -> lerp(fill, Color.White, PRESSED_TINT)
            else -> fill
        }
        if (!plain) Box(Modifier.matchParentSize().background(background, shape))
        val foreground = when {
            plain -> if (pressed) colors.keyHeld else MaterialTheme.colorScheme.onSurface
            fill != null -> Color.White
            pressed -> colors.onKeyHeld
            else -> colors.onKeyNormal
        }
        if (icon != null) Canvas(Modifier.matchParentSize()) { icon(foreground) }
        if (label.isNotEmpty()) {
            Text(
                label,
                color = foreground,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun Io4SwitchKey(
    modifier: Modifier,
    label: String,
    switch: Io4Switch,
    state: Io4UiState,
    callbacks: Io4Callbacks,
    shape: Shape = CircleShape,
    fill: Color? = null
) = Io4Key(modifier, label, state.haptics, { callbacks.onSwitch(switch, true) }, { callbacks.onSwitch(switch, false) }, shape, fill)

@Composable
internal fun Io4SystemKey(
    modifier: Modifier,
    key: SystemKey,
    state: Io4UiState,
    callbacks: Io4Callbacks
) = when (key) {
    SystemKey.TEST -> Io4SwitchKey(modifier, stringResource(R.string.io4_test), Io4System.TEST, state, callbacks, SystemKeyShape)
    SystemKey.SERVICE -> Io4SwitchKey(modifier, stringResource(R.string.io4_service), Io4System.SERVICE, state, callbacks, SystemKeyShape)
    SystemKey.COIN -> {
        val blockedColor = MaterialTheme.colorScheme.error
        Io4Key(modifier, "", state.haptics, callbacks.onCoin, icon = { color ->
            if (state.coinBlocked) {
                coinSlotIcon(color.copy(alpha = CoinIcon.BLOCKED_ALPHA))
                blockedSlash(blockedColor)
            } else {
                coinSlotIcon(color)
            }
        }, plain = true)
    }
}

@Composable
internal fun Io4Status(state: Io4UiState, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val small = MaterialTheme.typography.labelSmall
        Text(stringResource(R.string.io4_status, "%02X".format(state.systemStatus)), style = small)
        Text(stringResource(R.string.io4_coins, state.coins), style = small)
    }
}

internal fun ledColor(rgb: Int) = Color(0xFF000000.toInt() or rgb)

private object CoinIcon {
    const val PLATE_W = 0.36f
    const val PLATE_H = 0.7f
    const val SLOT_W = 0.07f
    const val SLOT_H = 0.42f
    const val STROKE = 0.05f
    const val SLASH = 0.32f
    const val BLOCKED_ALPHA = 0.4f
}

private fun DrawScope.coinSlotIcon(color: Color) {
    val unit = size.minDimension
    val plate = Size(unit * CoinIcon.PLATE_W, unit * CoinIcon.PLATE_H)
    val slot = Size(unit * CoinIcon.SLOT_W, unit * CoinIcon.SLOT_H)
    val stroke = unit * CoinIcon.STROKE
    drawRoundRect(
        color,
        topLeft = Offset(center.x - plate.width / 2, center.y - plate.height / 2),
        size = plate,
        cornerRadius = CornerRadius(stroke * 2),
        style = Stroke(stroke)
    )
    drawRoundRect(
        color,
        topLeft = Offset(center.x - slot.width / 2, center.y - slot.height / 2),
        size = slot,
        cornerRadius = CornerRadius(slot.width / 2)
    )
}

private fun DrawScope.blockedSlash(color: Color) {
    val unit = size.minDimension
    val reach = unit * CoinIcon.SLASH
    drawLine(
        color,
        Offset(center.x - reach, center.y + reach),
        Offset(center.x + reach, center.y - reach),
        strokeWidth = unit * CoinIcon.STROKE,
        cap = StrokeCap.Round
    )
}
