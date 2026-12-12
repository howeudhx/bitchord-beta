package com.music.bitchord.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * The four update screens.
 *
 * Every release is shown on a different one — the stage comes from the version
 * number itself (see `UpdateFeed.stageOf`), so 1.7 and 1.8 can never share a
 * layout. They are four takes on the same event rather than four skins: a
 * growing aurora, an orbit completing, a scan finding a result, a poster with
 * the number as the picture.
 */
internal enum class UpdateStage {
    AURORA,
    ORBIT,
    GRID,
    TAPE;

    companion object {
        fun of(index: Int): UpdateStage = entries[((index % entries.size) + entries.size) % entries.size]
    }
}

internal data class UpdatePalette(
    val base: Color,
    val deep: Color,
    val ink: Color,
    val accent: Color,
    val secondary: Color,
    val warm: Color,
)

internal fun paletteOf(stage: UpdateStage): UpdatePalette = when (stage) {
    UpdateStage.AURORA -> UpdatePalette(
        base = Color(0xFF04060D),
        deep = Color(0xFF0B1727),
        ink = Color(0xFFEDF3FF),
        accent = Color(0xFF6EF7C7),
        secondary = Color(0xFF7AA6FF),
        warm = Color(0xFFC9A2FF),
    )

    UpdateStage.ORBIT -> UpdatePalette(
        base = Color(0xFF060310),
        deep = Color(0xFF160B2B),
        ink = Color(0xFFF7EDFF),
        accent = Color(0xFFFF8AD4),
        secondary = Color(0xFF9B8CFF),
        warm = Color(0xFFFFD37A),
    )

    UpdateStage.GRID -> UpdatePalette(
        base = Color(0xFF05070A),
        deep = Color(0xFF0C1418),
        ink = Color(0xFFE8F2F6),
        accent = Color(0xFF5FE38C),
        secondary = Color(0xFF7FD8FF),
        warm = Color(0xFFFFE08A),
    )

    UpdateStage.TAPE -> UpdatePalette(
        base = Color(0xFF0F040A),
        deep = Color(0xFF220914),
        ink = Color(0xFFFFF2F6),
        accent = Color(0xFFFF4D6D),
        secondary = Color(0xFFFFD23F),
        warm = Color(0xFF48E9FF),
    )
}

/** The moving picture behind each screen. [motion] is 0..1 and frozen when animations are off. */
@Composable
internal fun StageBackdrop(stage: UpdateStage, palette: UpdatePalette, motion: Float) {
    val drift = remember(stage) { List(46) { Offset(Random(it * 31 + 7).nextFloat(), Random(it * 17 + 3).nextFloat()) } }
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.verticalGradient(listOf(palette.deep, palette.base, palette.base)))
        when (stage) {
            UpdateStage.AURORA -> aurora(palette, motion, drift)
            UpdateStage.ORBIT -> orbitField(palette, motion, drift)
            UpdateStage.GRID -> gridField(palette, motion)
            UpdateStage.TAPE -> tapeField(palette, motion)
        }
    }
}

private fun DrawScope.aurora(palette: UpdatePalette, motion: Float, stars: List<Offset>) {
    stars.forEachIndexed { index, point ->
        val twinkle = 0.25f + 0.55f * ((sin((motion * 6.28f) + index) + 1f) / 2f)
        drawCircle(
            color = Color.White.copy(alpha = twinkle * 0.5f),
            radius = 1.2.dp.toPx() + (index % 3) * 0.5.dp.toPx(),
            center = Offset(point.x * size.width, point.y * size.height * 0.7f),
        )
    }
    val ribbons = listOf(
        Triple(palette.accent, 0.16f, 0f),
        Triple(palette.secondary, 0.34f, 2.1f),
        Triple(palette.warm, 0.52f, 4.3f),
    )
    ribbons.forEachIndexed { index, (color, anchor, phase) ->
        val amplitude = size.height * (0.055f + index * 0.012f)
        val path = Path().apply {
            moveTo(0f, size.height * anchor)
            var x = 0f
            while (x <= size.width) {
                val wave = sin((x / size.width) * 3.4f * PI.toFloat() + motion * 6.28f + phase) * amplitude
                val second = sin((x / size.width) * 7.1f * PI.toFloat() - motion * 4.2f + phase) * amplitude * 0.35f
                lineTo(x, size.height * anchor + wave + second)
                x += size.width / 48f
            }
        }
        listOf(96f, 54f, 18f).forEachIndexed { glow, width ->
            drawPath(
                path = path,
                brush = Brush.horizontalGradient(
                    listOf(
                        color.copy(alpha = 0.02f),
                        color.copy(alpha = 0.10f + 0.05f * index),
                        color.copy(alpha = 0.02f),
                    ),
                ),
                style = Stroke(width = width.dp.toPx() * (1f - glow * 0.25f), cap = StrokeCap.Round),
            )
        }
    }
    drawCircle(
        brush = Brush.radialGradient(
            listOf(palette.secondary.copy(alpha = 0.22f), Color.Transparent),
            center = Offset(size.width * 0.82f, size.height * 0.12f),
            radius = size.minDimension * 0.7f,
        ),
        radius = size.minDimension * 0.7f,
        center = Offset(size.width * 0.82f, size.height * 0.12f),
    )
}

private fun DrawScope.orbitField(palette: UpdatePalette, motion: Float, stars: List<Offset>) {
    val center = Offset(size.width * 0.5f, size.height * 0.36f)
    drawCircle(
        brush = Brush.radialGradient(
            listOf(palette.secondary.copy(alpha = 0.20f), palette.accent.copy(alpha = 0.06f), Color.Transparent),
            center = center,
            radius = size.minDimension * 0.62f,
        ),
        radius = size.minDimension * 0.62f,
        center = center,
    )
    stars.take(34).forEachIndexed { index, point ->
        val twinkle = 0.2f + 0.6f * ((sin(motion * 6.28f * 1.4f + index) + 1f) / 2f)
        drawCircle(Color.White.copy(alpha = twinkle * 0.35f), 0.9.dp.toPx(), Offset(point.x * size.width, point.y * size.height))
    }
    listOf(0.32f, 0.46f, 0.62f).forEachIndexed { index, radius ->
        drawCircle(
            color = palette.ink.copy(alpha = 0.10f - index * 0.02f),
            radius = size.minDimension * radius,
            center = center,
            style = Stroke(width = 1.dp.toPx()),
        )
    }
    val sprite = (motion * 6.28f)
    listOf(0.46f to palette.accent, 0.62f to palette.warm).forEachIndexed { index, (radius, color) ->
        val angle = sprite * (if (index == 0) 1f else -0.6f) + index * 1.7f
        val point = Offset(
            center.x + cos(angle) * size.minDimension * radius,
            center.y + sin(angle) * size.minDimension * radius,
        )
        drawCircle(color.copy(alpha = 0.10f), 14.dp.toPx(), point)
        drawCircle(color.copy(alpha = 0.85f), 3.dp.toPx(), point)
    }
}

private fun DrawScope.gridField(palette: UpdatePalette, motion: Float) {
    val step = 26.dp.toPx()
    var y = step / 2
    while (y < size.height) {
        var x = step / 2
        while (x < size.width) {
            drawCircle(palette.ink.copy(alpha = 0.07f), 1.dp.toPx(), Offset(x, y))
            x += step
        }
        y += step
    }
    val bandY = (motion % 1f) * size.height
    drawRect(
        brush = Brush.verticalGradient(
            listOf(Color.Transparent, palette.accent.copy(alpha = 0.16f), Color.Transparent),
            startY = bandY - size.height * 0.14f,
            endY = bandY + size.height * 0.14f,
        ),
        topLeft = Offset(0f, bandY - size.height * 0.14f),
        size = Size(size.width, size.height * 0.28f),
    )
    drawLine(
        color = palette.accent.copy(alpha = 0.5f),
        start = Offset(0f, bandY),
        end = Offset(size.width, bandY),
        strokeWidth = 1.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f)),
    )
    drawLine(
        color = palette.ink.copy(alpha = 0.06f),
        start = Offset(size.width * 0.08f, 0f),
        end = Offset(size.width * 0.08f, size.height),
        strokeWidth = 1.dp.toPx(),
    )
}

private fun DrawScope.tapeField(palette: UpdatePalette, motion: Float) {
    rotate(-9f) {
        var offset = -size.height
        var index = 0
        while (offset < size.height * 2) {
            val alpha = if (index % 2 == 0) 0.07f else 0.03f
            drawRect(
                color = palette.accent.copy(alpha = alpha),
                topLeft = Offset(-size.width * 0.4f + motion * 40f, offset),
                size = Size(size.width * 2f, 12.dp.toPx()),
            )
            offset += 34.dp.toPx()
            index++
        }
    }
    val bars = 26
    val barWidth = size.width / bars
    for (i in 0 until bars) {
        val level = 0.18f + 0.72f * ((sin(i * 0.7f + motion * 6.28f) + 1f) / 2f) * (0.4f + 0.6f * ((i * 37 % 11) / 11f))
        val height = size.height * 0.22f * level
        drawRect(
            brush = Brush.verticalGradient(
                listOf(palette.secondary.copy(alpha = 0.55f), palette.accent.copy(alpha = 0.12f)),
                startY = size.height - height,
                endY = size.height,
            ),
            topLeft = Offset(i * barWidth + barWidth * 0.18f, size.height - height),
            size = Size(barWidth * 0.64f, height),
        )
    }
    drawRect(
        brush = Brush.radialGradient(
            listOf(Color.Transparent, palette.base.copy(alpha = 0.85f)),
            center = Offset(size.width * 0.5f, size.height * 0.18f),
            radius = size.maxDimension * 0.75f,
        ),
    )
}

/** A soft round glow used behind the hero of every stage. */
@Composable
internal fun StageGlow(palette: UpdatePalette, modifier: Modifier = Modifier, strength: Float = 0.35f) {
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(palette.accent.copy(alpha = strength), Color.Transparent),
                ),
                radius = size.minDimension * 0.5f,
            )
        }
    }
}
