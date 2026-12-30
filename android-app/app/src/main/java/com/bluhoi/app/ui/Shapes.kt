package com.bluhoi.app.ui

import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.star
import kotlin.math.max
import kotlin.math.min

/**
 * Органические фигуры виджетов в духе Material 3 Expressive / Google Pixel.
 * Всё строится через androidx.graphics.shapes: RoundedPolygon + Morph, дальше
 * список кубических сегментов масштабируется под размер Canvas.
 */
object BluHoiShapes {

    /** «Цветок» статуса: 12 лепестков, волнистый контур (radius = 1f, innerRadius = 0.74f). */
    val blossom: RoundedPolygon = RoundedPolygon.star(
        numVerticesPerRadius = 12,
        radius = 1f,
        innerRadius = 0.74f,
        rounding = CornerRounding(0.30f, 0.95f),
    )

    /** Тот же цветок, но раскрытый — вторая фаза морфинга. */
    val bloomWide: RoundedPolygon = RoundedPolygon.star(
        numVerticesPerRadius = 12,
        radius = 1f,
        innerRadius = 0.88f,
        rounding = CornerRounding(0.42f, 0.95f),
    )

    /** Плавный морфинг лепестков для анимации «дыхания» виджета. */
    val blossomMorph: Morph = Morph(blossom, bloomWide)

    /** Скруглённый восьмиугольник для контрастных бейджей. */
    val badge: RoundedPolygon = RoundedPolygon.star(
        numVerticesPerRadius = 8,
        radius = 1f,
        innerRadius = 0.92f,
        rounding = CornerRounding(0.55f, 1f),
    )

    /** Путь цветка, вписанный в прямоугольник size с отступом inset. */
    fun blossomPath(width: Float, height: Float, progress: Float, inset: Float = 0f): Path {
        val cubics = when {
            progress <= 0f -> blossom.cubics
            progress >= 1f -> bloomWide.cubics
            else -> blossomMorph.asCubics(progress)
        }
        return pathFrom(cubics, width, height, inset)
    }

    fun badgePath(width: Float, height: Float, inset: Float = 0f): Path =
        pathFrom(badge.cubics, width, height, inset)

    private fun pathFrom(cubics: List<Cubic>, width: Float, height: Float, inset: Float): Path {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        cubics.forEach { cubic ->
            listOf(
                cubic.anchor0X to cubic.anchor0Y,
                cubic.control0X to cubic.control0Y,
                cubic.control1X to cubic.control1Y,
                cubic.anchor1X to cubic.anchor1Y,
            ).forEach { (x, y) ->
                minX = min(minX, x)
                minY = min(minY, y)
                maxX = max(maxX, x)
                maxY = max(maxY, y)
            }
        }
        val spanX = (maxX - minX).coerceAtLeast(1e-4f)
        val spanY = (maxY - minY).coerceAtLeast(1e-4f)
        val targetW = (width - 2f * inset).coerceAtLeast(1f)
        val targetH = (height - 2f * inset).coerceAtLeast(1f)
        val scale = min(targetW / spanX, targetH / spanY)
        val originX = inset + (targetW - spanX * scale) / 2f - minX * scale
        val originY = inset + (targetH - spanY * scale) / 2f - minY * scale

        fun sx(value: Float): Float = value * scale + originX
        fun sy(value: Float): Float = value * scale + originY

        return Path().apply {
            fillType = PathFillType.NonZero
            if (cubics.isEmpty()) return@apply
            moveTo(sx(cubics.first().anchor0X), sy(cubics.first().anchor0Y))
            cubics.forEach { cubic ->
                cubicTo(
                    sx(cubic.control0X), sy(cubic.control0Y),
                    sx(cubic.control1X), sy(cubic.control1Y),
                    sx(cubic.anchor1X), sy(cubic.anchor1Y),
                )
            }
            close()
        }
    }
}

/** Капсула-«таблетка»: органический контейнер с разными радиусами концов. */
fun capsulePath(width: Float, height: Float, startRatio: Float = 0.5f, endRatio: Float = 0.42f): Path {
    val radiusStart = height * startRatio
    val radiusEnd = height * endRatio
    return Path().apply {
        moveTo(radiusStart, 0f)
        lineTo(width - radiusEnd, 0f)
        cubicTo(
            width - radiusEnd + radiusEnd * 0.55f, 0f,
            width, radiusEnd * 0.45f,
            width, radiusEnd,
        )
        lineTo(width, height - radiusEnd)
        cubicTo(
            width, height - radiusEnd * 0.45f,
            width - radiusEnd + radiusEnd * 0.55f, height,
            width - radiusEnd, height,
        )
        lineTo(radiusStart, height)
        cubicTo(
            radiusStart - radiusStart * 0.55f, height,
            0f, height - radiusStart * 0.45f,
            0f, height - radiusStart,
        )
        lineTo(0f, radiusStart)
        cubicTo(
            0f, radiusStart * 0.45f,
            radiusStart - radiusStart * 0.55f, 0f,
            radiusStart, 0f,
        )
        close()
    }
}
