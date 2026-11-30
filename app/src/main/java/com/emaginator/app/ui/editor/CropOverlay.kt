package com.emaginator.app.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.emaginator.app.imaging.NRect
import com.emaginator.app.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.min

private const val MIN = 0.08f

/** Where an image of [w]×[h] lands inside [container] with ContentScale.Fit. */
fun fitRect(container: Size, w: Int, h: Int): Rect {
    if (w <= 0 || h <= 0 || container.width <= 0f) return Rect.Zero
    val s = min(container.width / w, container.height / h)
    val dw = w * s; val dh = h * s
    val l = (container.width - dw) / 2f; val t = (container.height - dh) / 2f
    return Rect(l, t, l + dw, t + dh)
}

/**
 * Drag the corners to resize (ratio-locked when a ratio is chosen), drag inside to move.
 * [ratioN] is the locked ratio in normalised units (width_n / height_n), or null for free.
 */
@Composable
fun CropOverlay(
    imageRect: Rect,
    crop: NRect,
    ratioN: Float?,
    onChange: (NRect) -> Unit,
    onEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(crop)
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)

    fun toPx(r: NRect) = Rect(
        imageRect.left + r.left * imageRect.width,
        imageRect.top + r.top * imageRect.height,
        imageRect.left + r.right * imageRect.width,
        imageRect.top + r.bottom * imageRect.height,
    )

    Canvas(
        modifier
            .fillMaxSize()
            .pointerInput(imageRect, ratioN) {
                var mode = -1
                var start = NRect.Full
                var acc = Offset.Zero
                val hitRadius = 40.dp.toPx()
                detectDragGestures(
                    onDragStart = { p ->
                        val r = toPx(current)
                        val corners = listOf(r.topLeft, r.topRight, r.bottomRight, r.bottomLeft)
                        val hit = corners.indexOfFirst { (it - p).getDistance() < hitRadius }
                        mode = when {
                            hit >= 0 -> hit
                            r.contains(p) -> 4
                            else -> -1
                        }
                        start = current
                        acc = Offset.Zero
                    },
                    onDragEnd = { if (mode >= 0) end(); mode = -1 },
                    onDragCancel = { if (mode >= 0) end(); mode = -1 },
                ) { ch, d ->
                    if (mode < 0 || imageRect.width <= 0f) return@detectDragGestures
                    ch.consume()
                    acc += d
                    val dx = acc.x / imageRect.width
                    val dy = acc.y / imageRect.height
                    change(if (mode == 4) move(start, dx, dy) else resize(start, mode, dx, dy, ratioN))
                }
            }
    ) {
        if (imageRect.width <= 0f) return@Canvas
        val r = toPx(crop)
        val shade = Color.Black.copy(alpha = 0.55f)
        // Shade outside the crop.
        drawRect(shade, imageRect.topLeft, Size(imageRect.width, r.top - imageRect.top))
        drawRect(shade, Offset(imageRect.left, r.bottom), Size(imageRect.width, imageRect.bottom - r.bottom))
        drawRect(shade, Offset(imageRect.left, r.top), Size(r.left - imageRect.left, r.height))
        drawRect(shade, Offset(r.right, r.top), Size(imageRect.right - r.right, r.height))

        val thin = 1.dp.toPx()
        drawRect(Color.White.copy(alpha = 0.9f), r.topLeft, r.size, style = Stroke(thin))
        for (i in 1..2) {
            val x = r.left + r.width * i / 3f
            val y = r.top + r.height * i / 3f
            drawLine(Color.White.copy(alpha = 0.35f), Offset(x, r.top), Offset(x, r.bottom), thin)
            drawLine(Color.White.copy(alpha = 0.35f), Offset(r.left, y), Offset(r.right, y), thin)
        }
        val len = 20.dp.toPx()
        val sw = 3.5.dp.toPx()
        val c = Palette.Text
        fun corner(p: Offset, sx: Float, sy: Float) {
            drawLine(c, p, Offset(p.x + len * sx, p.y), sw, StrokeCap.Round)
            drawLine(c, p, Offset(p.x, p.y + len * sy), sw, StrokeCap.Round)
        }
        corner(r.topLeft, 1f, 1f)
        corner(r.topRight, -1f, 1f)
        corner(r.bottomRight, -1f, -1f)
        corner(r.bottomLeft, 1f, -1f)
    }
}

private fun move(s: NRect, dx: Float, dy: Float): NRect {
    val mx = dx.coerceIn(-s.left, 1f - s.right)
    val my = dy.coerceIn(-s.top, 1f - s.bottom)
    return NRect(s.left + mx, s.top + my, s.right + mx, s.bottom + my)
}

/** Corner order: 0 TL, 1 TR, 2 BR, 3 BL. The opposite corner stays anchored. */
private fun resize(s: NRect, corner: Int, dx: Float, dy: Float, rn: Float?): NRect {
    val leftSide = corner == 0 || corner == 3
    val topSide = corner == 0 || corner == 1
    val ax = if (leftSide) s.right else s.left
    val ay = if (topSide) s.bottom else s.top
    val mx = ((if (leftSide) s.left else s.right) + dx).coerceIn(0f, 1f)
    val my = ((if (topSide) s.top else s.bottom) + dy).coerceIn(0f, 1f)
    val maxW = if (leftSide) ax else 1f - ax
    val maxH = if (topSide) ay else 1f - ay
    var w = (if (leftSide) ax - mx else mx - ax).coerceIn(MIN, maxW)
    var h = (if (topSide) ay - my else my - ay).coerceIn(MIN, maxH)
    if (rn != null) {
        if (w / h > rn) w = h * rn else h = w / rn
        if (w > maxW) { w = maxW; h = w / rn }
        if (h > maxH) { h = maxH; w = h * rn }
    }
    val l = if (leftSide) ax - w else ax
    val t = if (topSide) ay - h else ay
    return NRect(l, t, l + abs(w), t + abs(h))
}
