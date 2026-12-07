package app.sucareto.hidora.profile.io4.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.sucareto.hidora.profile.io4.ChunithmLayout
import app.sucareto.hidora.ui.theme.LocalAppExtraColors
import kotlin.math.floor

private object ChunithmDimens {
    const val TOWER_W = 0.035f
    const val AIR_TOP = 0.1f
    const val AIR_BOTTOM = 0.86f
    const val COIN_W = 0.09f
    const val COIN_X = 0.9f
    const val TEST_W = 0.09f
    const val TEST_H = 0.09f
    const val TEST_Y = 0.94f
    const val TEST_DX = 0.05f
    const val STATUS_Y = 0.01f
    const val BEAM_STROKE_DP = 2f
    const val BLOCKED_STROKE_DP = 6f
    const val EMITTER_DP = 5f
}

private object ChunithmColors {
    val Beam = Color(0xFFD32F2F)
    val Tower = Color(0xFFE6E6EC)
}

private fun beamAt(y: Float, height: Float): Int? {
    val top = height * ChunithmDimens.AIR_TOP
    val bottom = height * ChunithmDimens.AIR_BOTTOM
    if (y <= top || y >= bottom) return null
    val band = (bottom - top) / ChunithmLayout.BEAM_COUNT
    return floor((bottom - y) / band).toInt().coerceIn(0, ChunithmLayout.BEAM_COUNT - 1)
}

@Composable
internal fun ChunithmScreen(state: Io4UiState, callbacks: Io4Callbacks) {
    val colors = LocalAppExtraColors.current
    val report by rememberUpdatedState(callbacks.onAir)
    val blockedBeams = state.airBeams
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                var last = emptySet<Int>()
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val height = size.height.toFloat()
                        val next = event.changes.filter { it.pressed }.mapNotNull { beamAt(it.position.y, height) }.toSet()
                        event.changes.forEach { it.consume() }
                        if (next != last) {
                            last = next
                            report(next)
                        }
                    }
                }
            }
        ) {
            val blocked = blockedBeams()
            val tower = size.width * ChunithmDimens.TOWER_W
            val top = size.height * ChunithmDimens.AIR_TOP
            val bottom = size.height * ChunithmDimens.AIR_BOTTOM
            val band = (bottom - top) / ChunithmLayout.BEAM_COUNT
            drawRect(ChunithmColors.Tower, Offset(0f, top), Size(tower, bottom - top))
            drawRect(ChunithmColors.Tower, Offset(size.width - tower, top), Size(tower, bottom - top))
            for (beam in 0 until ChunithmLayout.BEAM_COUNT) {
                val y = bottom - band * (beam + 0.5f)
                val isBlocked = beam in blocked
                val color = if (isBlocked) colors.keyHeld else ChunithmColors.Beam
                drawLine(
                    color,
                    Offset(tower, y),
                    Offset(size.width - tower, y),
                    strokeWidth = (if (isBlocked) ChunithmDimens.BLOCKED_STROKE_DP else ChunithmDimens.BEAM_STROKE_DP).dp.toPx()
                )
                val emitterX = if (beam % 2 == 0) size.width - tower / 2 else tower / 2
                drawCircle(color, ChunithmDimens.EMITTER_DP.dp.toPx(), Offset(emitterX, y))
            }
        }
        Io4SystemKey(
            Modifier.at(w * ChunithmDimens.COIN_X, h * ChunithmDimens.TEST_Y, w * ChunithmDimens.COIN_W, h * ChunithmDimens.TEST_H),
            SystemKey.COIN,
            state,
            callbacks
        )
        listOf(SystemKey.TEST to -1, SystemKey.SERVICE to 1).forEach { (key, side) ->
            Io4SystemKey(
                Modifier.at(w / 2 + w * ChunithmDimens.TEST_DX * side, h * ChunithmDimens.TEST_Y, w * ChunithmDimens.TEST_W, h * ChunithmDimens.TEST_H),
                key,
                state,
                callbacks
            )
        }
        Io4Status(state, modifier = Modifier.align(Alignment.TopCenter).offset(y = h * ChunithmDimens.STATUS_Y))
    }
}
