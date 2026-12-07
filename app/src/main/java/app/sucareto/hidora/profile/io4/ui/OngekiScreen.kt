package app.sucareto.hidora.profile.io4.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.sucareto.hidora.R
import app.sucareto.hidora.profile.io4.LeverMode
import app.sucareto.hidora.profile.io4.OngekiLayout
import app.sucareto.hidora.ui.theme.LocalAppExtraColors
import kotlin.math.roundToInt

private object OngekiDimens {
    const val SIDE_W = 0.07f
    const val SIDE_TOP = 0.06f
    const val SIDE_BOTTOM = 0.94f
    val BUTTON_X = floatArrayOf(0.155f, 0.275f, 0.395f)
    const val BUTTON_Y = 0.74f
    const val BUTTON_OF_WIDTH = 0.1f
    const val BUTTON_OF_HEIGHT = 0.3f
    const val MENU_X = 0.215f
    const val MENU_Y = 0.42f
    const val MENU_OF_BUTTON = 0.4f
    val TEST_X = floatArrayOf(0.15f, 0.25f)
    const val COIN_X = 0.85f
    const val SYSTEM_Y = 0.1f
    const val SYSTEM_W = 0.085f
    const val SYSTEM_H = 0.1f
    const val STATUS_Y = 0.04f
    const val LEVER_Y = 0.32f
    const val LEVER_W = 0.4f
    const val LEVER_H = 0.36f
    const val LEVER_KNOB_W = 0.045f
    const val LEVER_KNOB_H = 0.55f
    const val LEVER_TRACK_H = 0.1f
    const val DIM_ALPHA = 0.35f
}

private object OngekiColors {
    val Buttons = listOf(Color(0xFFE53935), Color(0xFF43A047), Color(0xFF1E88E5))
    val Menus = listOf(Color(0xFFC62828), Color(0xFFF9A825))
    val Side = Color(0xFFB040C8)
}

@Composable
internal fun OngekiScreen(state: Io4UiState, callbacks: Io4Callbacks) {
    val colors = LocalAppExtraColors.current
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        val sideW = w * OngekiDimens.SIDE_W
        val sideH = h * (OngekiDimens.SIDE_BOTTOM - OngekiDimens.SIDE_TOP)
        val sideShape = RoundedCornerShape(12.dp)
        val keyShape = RoundedCornerShape(6.dp)
        val button = minOf(w * OngekiDimens.BUTTON_OF_WIDTH, h * OngekiDimens.BUTTON_OF_HEIGHT)
        for (side in 0 until OngekiLayout.SIDES) {
            fun x(fraction: Float): Dp = w * (if (side == 0) fraction else 1f - fraction)
            Io4SwitchKey(
                Modifier.at(x(OngekiDimens.SIDE_W / 2), h / 2, sideW, sideH),
                stringResource(R.string.io4_side),
                OngekiLayout.sideButton(side),
                state,
                callbacks,
                sideShape,
                OngekiColors.Side
            )
            Io4SwitchKey(
                Modifier.at(x(OngekiDimens.MENU_X), h * OngekiDimens.MENU_Y, button * OngekiDimens.MENU_OF_BUTTON),
                "",
                OngekiLayout.menu(side),
                state,
                callbacks,
                keyShape,
                OngekiColors.Menus[side]
            )
            for (index in 0 until OngekiLayout.BUTTONS) {
                val base = OngekiColors.Buttons[index]
                val fill = when (val light = OngekiLayout.buttonLight(state.outputs, side, index)) {
                    null -> base
                    0 -> base.copy(alpha = OngekiDimens.DIM_ALPHA).compositeOver(colors.keyNormal)
                    else -> ledColor(light)
                }
                val column = if (side == 0) index else OngekiLayout.BUTTONS - 1 - index
                Io4SwitchKey(
                    Modifier.at(x(OngekiDimens.BUTTON_X[column]), h * OngekiDimens.BUTTON_Y, button),
                    "",
                    OngekiLayout.button(side, index),
                    state,
                    callbacks,
                    keyShape,
                    fill
                )
            }
        }
        fun system(x: Float) = Modifier.at(w * x, h * OngekiDimens.SYSTEM_Y, w * OngekiDimens.SYSTEM_W, h * OngekiDimens.SYSTEM_H)
        Io4SystemKey(system(OngekiDimens.TEST_X[0]), SystemKey.TEST, state, callbacks)
        Io4SystemKey(system(OngekiDimens.TEST_X[1]), SystemKey.SERVICE, state, callbacks)
        Io4SystemKey(system(OngekiDimens.COIN_X), SystemKey.COIN, state, callbacks)
        Io4Status(state, modifier = Modifier.align(Alignment.TopCenter).offset(y = h * OngekiDimens.STATUS_Y))
        Lever(
            modifier = Modifier.at(w / 2, h * OngekiDimens.LEVER_Y, w * OngekiDimens.LEVER_W, h * OngekiDimens.LEVER_H),
            knobWidth = w * OngekiDimens.LEVER_KNOB_W,
            position = state.lever,
            mode = state.leverMode,
            onMove = callbacks.onLever
        )
    }
}

@Composable
private fun Lever(modifier: Modifier, knobWidth: Dp, position: () -> Float, mode: LeverMode, onMove: (Float) -> Unit) {
    val current by rememberUpdatedState(position)
    val currentMode by rememberUpdatedState(mode)
    val move by rememberUpdatedState(onMove)
    val currentKnobWidth by rememberUpdatedState(knobWidth)
    BoxWithConstraints(
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val knob = currentKnobWidth.toPx()
                val travel = (size.width - knob).coerceAtLeast(1f)
                fun absolute(x: Float) = ((x - knob / 2) / travel * 2 - 1).coerceIn(-1f, 1f)
                val start = current()
                if (currentMode == LeverMode.ABSOLUTE) move(absolute(down.position.x))
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    change.consume()
                    move(
                        when (currentMode) {
                            LeverMode.ABSOLUTE -> absolute(change.position.x)
                            LeverMode.RELATIVE -> (start + (change.position.x - down.position.x) / travel * 2).coerceIn(-1f, 1f)
                        }
                    )
                }
            }
        }
    ) {
        val trackShape = RoundedCornerShape(50)
        Box(
            Modifier.align(Alignment.Center).size(maxWidth, maxHeight * OngekiDimens.LEVER_TRACK_H)
                .background(MaterialTheme.colorScheme.surfaceVariant, trackShape)
        )
        val travel = maxWidth - knobWidth
        Box(
            Modifier.align(Alignment.CenterStart)
                .offset { IntOffset((travel.toPx() * ((position() + 1f) / 2f)).roundToInt(), 0) }
                .size(knobWidth, maxHeight * OngekiDimens.LEVER_KNOB_H)
                .background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(50))
        )
    }
}
