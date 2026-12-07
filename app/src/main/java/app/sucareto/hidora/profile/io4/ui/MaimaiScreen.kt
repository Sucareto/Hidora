package app.sucareto.hidora.profile.io4.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sucareto.hidora.R
import app.sucareto.hidora.profile.io4.Io4Outputs
import app.sucareto.hidora.profile.io4.MaimaiLayout
import app.sucareto.hidora.profile.io4.MaimaiPlayers
import app.sucareto.hidora.ui.theme.LocalAppExtraColors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private object MaimaiDimens {
    const val RING_OF_HEIGHT = 0.4f
    const val RING_OF_WIDTH = 0.19f
    const val SINGLE_RING_OF_WIDTH = 0.3f
    const val RING_CENTER_Y = 0.47f
    const val INNER = 0.66f
    const val HIT_INNER = 0.5f
    const val HIT_OUTER = 1.06f
    const val SEGMENT_DEG = 45f
    const val GAP_DEG = 3f
    const val BOTH_CENTER_X = 0.25f
    const val SINGLE_CENTER_X = 0.42f
    const val SINGLE_COLUMN_X = 0.86f
    const val BILLBOARD_TOP = 0.015f
    const val BILLBOARD_H = 0.03f
    const val BILLBOARD_OF_RING = 1.6f
    const val BILLBOARD_CORNER_DP = 4f
    const val CAMERA_Y = 0.07f
    const val CAMERA_LENS_OF_HEIGHT = 0.03f
    const val SELECT_OF_WIDTH = 0.045f
    const val SELECT_OF_HEIGHT = 0.13f
    const val SELECT_OF_RING = 0.38f
    const val SELECT_DX = 0.03f
    const val SELECT_LABEL_GAP_DP = 20f
    const val CODE_READER_OF_RING = 0.86f
    const val CODE_READER_W = 0.032f
    const val CODE_READER_H = 0.028f
    const val CODE_READER_GAP_DP = 3f
    const val CODE_READER_FRAME_DP = 3f
    const val BOTTOM_Y = 0.94f
    const val BOTTOM_KEY_W = 0.075f
    const val BOTTOM_KEY_H = 0.09f
    const val BOTTOM_DX = 0.09f
}

private object CameraShape {
    const val HOUSING_W = 3.2f
    const val HOUSING_H = 2.6f
    const val HOUSING_CORNER = 0.5f
    const val LENS = 0.55f
    const val RING = 0.85f
    const val RING_STROKE = 0.25f
    const val GLOW_STROKE = 0.7f
    const val GLOW_ALPHA = 0.35f
    const val REC_X = 1.25f
    const val REC_Y = 0.85f
    const val REC_R = 0.18f
}

private object MaimaiColors {
    val Select = listOf(Color(0xFF1E88E5), Color(0xFFE53935))
    val Housing = Color(0xFF2B2B2E)
    val Lens = Color(0xFF0E0E12)
    val LampOff = Color(0xFF55555A)
    val LampOn = Color.White
    val RecOn = Color(0xFFFF1744)
    val RecOff = Color(0xFF5A2A2E)
}

private val LeftTriangle = GenericShape { size, _ ->
    moveTo(0f, size.height / 2)
    lineTo(size.width, 0f)
    lineTo(size.width, size.height)
    close()
}

private val RightTriangle = GenericShape { size, _ ->
    moveTo(size.width, size.height / 2)
    lineTo(0f, 0f)
    lineTo(0f, size.height)
    close()
}

@Composable
internal fun MaimaiScreen(state: Io4UiState, callbacks: Io4Callbacks) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        val players = when (state.maimaiPlayers) {
            MaimaiPlayers.BOTH -> listOf(0, 1)
            MaimaiPlayers.P1 -> listOf(0)
            MaimaiPlayers.P2 -> listOf(1)
        }
        val single = players.size == 1
        val outer = minOf(h * MaimaiDimens.RING_OF_HEIGHT, w * if (single) MaimaiDimens.SINGLE_RING_OF_WIDTH else MaimaiDimens.RING_OF_WIDTH)
        val ringY = h * MaimaiDimens.RING_CENTER_Y
        val ringTop = ringY - outer
        val ringCenters = players.mapIndexed { slot, player ->
            player to w * when {
                single -> if (player == 0) MaimaiDimens.SINGLE_CENTER_X else 1f - MaimaiDimens.SINGLE_CENTER_X
                slot == 0 -> MaimaiDimens.BOTH_CENTER_X
                else -> 1f - MaimaiDimens.BOTH_CENTER_X
            }
        }
        val columnX = w * when {
            !single -> 0.5f
            players.single() == 0 -> MaimaiDimens.SINGLE_COLUMN_X
            else -> 1f - MaimaiDimens.SINGLE_COLUMN_X
        }
        val codeReaderY = ringTop + outer * 2 * MaimaiDimens.CODE_READER_OF_RING
        CabinetLamps(state.outputs, players, ringCenters, outer, columnX, codeReaderY)
        for ((player, cx) in ringCenters) {
            key(player) {
                ButtonRing(
                    modifier = Modifier.at(cx, ringY, outer * 2 * MaimaiDimens.HIT_OUTER),
                    player = player,
                    outer = outer,
                    state = state,
                    callbacks = callbacks
                )
            }
        }

        val select = minOf(w * MaimaiDimens.SELECT_OF_WIDTH, h * MaimaiDimens.SELECT_OF_HEIGHT)
        val selectY = ringTop + outer * 2 * MaimaiDimens.SELECT_OF_RING
        for (player in players) {
            val dx = if (single) 0.dp else w * MaimaiDimens.SELECT_DX * (if (player == 0) -1 else 1)
            Text(
                stringResource(R.string.io4_player, player + 1),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.TopCenter)
                    .offset(x = columnX - w / 2 + dx, y = selectY - select / 2 - MaimaiDimens.SELECT_LABEL_GAP_DP.dp)
            )
            Io4SwitchKey(
                Modifier.at(columnX + dx, selectY, select),
                "",
                MaimaiLayout.select(player),
                state,
                callbacks,
                if (player == 0) LeftTriangle else RightTriangle,
                MaimaiColors.Select[player]
            )
        }
        listOf(SystemKey.TEST to -1, SystemKey.COIN to 0, SystemKey.SERVICE to 1).forEach { (key, side) ->
            Io4SystemKey(
                Modifier.at(
                    columnX + w * MaimaiDimens.BOTTOM_DX * side,
                    h * MaimaiDimens.BOTTOM_Y,
                    w * MaimaiDimens.BOTTOM_KEY_W,
                    h * MaimaiDimens.BOTTOM_KEY_H
                ),
                key,
                state,
                callbacks
            )
        }
    }
}

@Composable
private fun CabinetLamps(outputs: Io4Outputs, players: List<Int>, ringCenters: List<Pair<Int, Dp>>, outer: Dp, columnX: Dp, codeReaderY: Dp) {
    val unlit = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxSize()) {
        val outerPx = outer.toPx()
        for ((player, cx) in ringCenters) {
            val rgb = MaimaiLayout.billboard(outputs, player)
            val width = outerPx * MaimaiDimens.BILLBOARD_OF_RING
            drawRoundRect(
                if (rgb == 0) unlit else ledColor(rgb),
                topLeft = Offset(cx.toPx() - width / 2, size.height * MaimaiDimens.BILLBOARD_TOP),
                size = Size(width, size.height * MaimaiDimens.BILLBOARD_H),
                cornerRadius = CornerRadius(MaimaiDimens.BILLBOARD_CORNER_DP.dp.toPx())
            )
        }
        playerCamera(
            Offset(columnX.toPx(), size.height * MaimaiDimens.CAMERA_Y),
            size.height * MaimaiDimens.CAMERA_LENS_OF_HEIGHT,
            MaimaiLayout.cameraRing(outputs),
            MaimaiLayout.cameraRec(outputs)
        )
        codeReader(Offset(columnX.toPx(), codeReaderY.toPx()), players.map { it to MaimaiLayout.qrLamp(outputs, it) })
    }
}

private fun DrawScope.playerCamera(center: Offset, unit: Float, ringOn: Boolean, recOn: Boolean) {
    val housing = Size(unit * CameraShape.HOUSING_W, unit * CameraShape.HOUSING_H)
    drawRoundRect(
        MaimaiColors.Housing,
        topLeft = Offset(center.x - housing.width / 2, center.y - housing.height / 2),
        size = housing,
        cornerRadius = CornerRadius(unit * CameraShape.HOUSING_CORNER)
    )
    val ringRadius = unit * CameraShape.RING
    if (ringOn) {
        drawCircle(MaimaiColors.LampOn.copy(alpha = CameraShape.GLOW_ALPHA), ringRadius, center, style = Stroke(unit * CameraShape.GLOW_STROKE))
    }
    drawCircle(if (ringOn) MaimaiColors.LampOn else MaimaiColors.LampOff, ringRadius, center, style = Stroke(unit * CameraShape.RING_STROKE))
    drawCircle(MaimaiColors.Lens, unit * CameraShape.LENS, center)
    drawCircle(
        if (recOn) MaimaiColors.RecOn else MaimaiColors.RecOff,
        unit * CameraShape.REC_R,
        Offset(center.x + unit * CameraShape.REC_X, center.y - unit * CameraShape.REC_Y)
    )
}

private fun DrawScope.codeReader(center: Offset, lamps: List<Pair<Int, Boolean>>) {
    val cell = Size(size.width * MaimaiDimens.CODE_READER_W, size.height * MaimaiDimens.CODE_READER_H)
    val gap = MaimaiDimens.CODE_READER_GAP_DP.dp.toPx()
    val frame = MaimaiDimens.CODE_READER_FRAME_DP.dp.toPx()
    val total = cell.width * lamps.size + gap * (lamps.size - 1)
    drawRoundRect(
        MaimaiColors.Housing,
        topLeft = Offset(center.x - total / 2 - frame, center.y - cell.height / 2 - frame),
        size = Size(total + frame * 2, cell.height + frame * 2),
        cornerRadius = CornerRadius(frame)
    )
    lamps.sortedBy { it.first }.forEachIndexed { index, (_, on) ->
        drawRect(
            if (on) MaimaiColors.LampOn else MaimaiColors.LampOff,
            topLeft = Offset(center.x - total / 2 + index * (cell.width + gap), center.y - cell.height / 2),
            size = cell
        )
    }
}

private fun segmentAt(offset: Offset, center: Offset, outer: Float): Int? {
    val dx = offset.x - center.x
    val dy = offset.y - center.y
    val r = hypot(dx, dy)
    if (r < outer * MaimaiDimens.HIT_INNER || r > outer * MaimaiDimens.HIT_OUTER) return null
    val deg = (Math.toDegrees(atan2(dx, -dy).toDouble()).toFloat() + 360f) % 360f
    return (deg / MaimaiDimens.SEGMENT_DEG).toInt().coerceIn(0, MaimaiLayout.BUTTONS - 1) + 1
}

@Composable
private fun ButtonRing(modifier: Modifier, player: Int, outer: Dp, state: Io4UiState, callbacks: Io4Callbacks) {
    val colors = LocalAppExtraColors.current
    val view = LocalView.current
    val measurer = rememberTextMeasurer()
    val haptic by rememberUpdatedState(state.haptics)
    val onSwitch by rememberUpdatedState(callbacks.onSwitch)
    val currentOuter by rememberUpdatedState(outer)
    var pressed by remember { mutableStateOf(emptySet<Int>()) }
    val screen = MaterialTheme.colorScheme.surfaceContainerLowest
    val labelColor = MaterialTheme.colorScheme.onSurface
    val playerLabel = stringResource(R.string.io4_player, player + 1)
    val numberLabels = remember(measurer) {
        (1..MaimaiLayout.BUTTONS).map { measurer.measure(it.toString(), TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold)) }
    }
    val title = remember(measurer, playerLabel) { measurer.measure(playerLabel, TextStyle(fontSize = 28.sp)) }
    Canvas(
        modifier = modifier.pointerInput(Unit) {
            val fingers = mutableMapOf<PointerId, Int>()
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val outerPx = currentOuter.toPx()
                    for (change in event.changes) {
                        val segment = if (change.pressed) segmentAt(change.position, center, outerPx) else null
                        if (segment == null) fingers.remove(change.id) else fingers[change.id] = segment
                        change.consume()
                    }
                    val now = fingers.values.toSet()
                    val before = pressed
                    if (now != before) {
                        (before - now).forEach { onSwitch(MaimaiLayout.button(player, it), false) }
                        val added = now - before
                        if (added.isNotEmpty() && haptic) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        added.forEach { onSwitch(MaimaiLayout.button(player, it), true) }
                        pressed = now
                    }
                }
            }
        }
    ) {
        val c = Offset(size.width / 2, size.height / 2)
        val outerPx = outer.toPx()
        val innerPx = outerPx * MaimaiDimens.INNER
        val thickness = outerPx - innerPx
        val mid = (outerPx + innerPx) / 2
        drawCircle(screen, innerPx, c)
        val arcTopLeft = Offset(c.x - mid, c.y - mid)
        val arcSize = Size(mid * 2, mid * 2)
        for (number in 1..MaimaiLayout.BUTTONS) {
            val startFromTop = (number - 1) * MaimaiDimens.SEGMENT_DEG + MaimaiDimens.GAP_DEG / 2
            drawArc(
                if (number in pressed) colors.keyHeld else colors.keyNormal,
                startAngle = startFromTop - 90f,
                sweepAngle = MaimaiDimens.SEGMENT_DEG - MaimaiDimens.GAP_DEG,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(thickness)
            )
            val angle = Math.toRadians(((number - 0.5f) * MaimaiDimens.SEGMENT_DEG).toDouble())
            val text = numberLabels[number - 1]
            drawText(
                text,
                color = if (number in pressed) colors.onKeyHeld else colors.onKeyNormal,
                topLeft = Offset(
                    c.x + mid * sin(angle).toFloat() - text.size.width / 2f,
                    c.y - mid * cos(angle).toFloat() - text.size.height / 2f
                )
            )
        }
        drawText(title, color = labelColor, topLeft = Offset(c.x - title.size.width / 2f, c.y - title.size.height / 2f))
    }
}
