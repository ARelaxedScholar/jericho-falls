package com.jerichofalls.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.computePeqResponseDb

/**
 * Crisp blueprint-style vector earbud silhouette (`Left` or `Right`, mirrored)
 * with subtle crosshair guides and an accent inner contour.
 *
 * Adapts geometry to the active Moondrop model:
 * - `PUDDING`: ergonomic bean-shaped IEM housing
 * - `EVO2`: over-ear Bluetooth earhook + 2-pin IEM housing
 * - `SPACE_TRAVEL2_RFCOMM` / `GOLDEN_AGES2`: Moondrop stem TWS silhouette
 */
@Composable
fun EarbudIllustration(
    profile: FfiDeviceProfile,
    isLeft: Boolean,
    isActive: Boolean,
    modifier: Modifier = Modifier.size(52.dp),
) {
    val accent = if (isActive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    }
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isActive) 0.85f else 0.32f)
    val guide = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 4f), 0f)

        // Subtle technical crosshair guides.
        drawLine(guide, Offset(w * 0.5f, h * 0.04f), Offset(w * 0.5f, h * 0.96f), 1.2f, pathEffect = dash)
        drawLine(guide, Offset(w * 0.06f, h * 0.48f), Offset(w * 0.94f, h * 0.48f), 1.2f, pathEffect = dash)

        withTransform({
            if (!isLeft) {
                scale(scaleX = -1f, scaleY = 1f, pivot = Offset(w * 0.5f, h * 0.5f))
            }
        }) {
            if (profile == FfiDeviceProfile.PUDDING) {
                // Smooth ergonomic bean-style IEM shell (MOONDROP Pudding).
                val outer = Path().apply {
                    moveTo(w * 0.28f, h * 0.24f)
                    cubicTo(w * 0.48f, h * 0.10f, w * 0.80f, h * 0.18f, w * 0.78f, h * 0.44f)
                    cubicTo(w * 0.77f, h * 0.68f, w * 0.62f, h * 0.84f, w * 0.40f, h * 0.80f)
                    cubicTo(w * 0.20f, h * 0.76f, w * 0.16f, h * 0.52f, w * 0.24f, h * 0.38f)
                    close()
                }
                val inner = Path().apply {
                    moveTo(w * 0.35f, h * 0.31f)
                    cubicTo(w * 0.50f, h * 0.21f, w * 0.70f, h * 0.27f, w * 0.69f, h * 0.45f)
                    cubicTo(w * 0.68f, h * 0.62f, w * 0.56f, h * 0.72f, w * 0.42f, h * 0.69f)
                    cubicTo(w * 0.29f, h * 0.66f, w * 0.27f, h * 0.48f, w * 0.32f, h * 0.38f)
                    close()
                }
                drawPath(outer, color = fill)
                drawPath(outer, color = outline, style = Stroke(width = 2.6f, join = StrokeJoin.Round))
                drawPath(inner, color = accent, style = Stroke(width = 2.2f, join = StrokeJoin.Round))
            } else if (profile == FfiDeviceProfile.EVO2) {
                // Wireless Bluetooth earhook adapter + 2-pin IEM shell (MOONDROP EVO 2).
                val hook = Path().apply {
                    moveTo(w * 0.36f, h * 0.44f)
                    cubicTo(w * 0.34f, h * 0.14f, w * 0.72f, h * 0.10f, w * 0.78f, h * 0.40f)
                    cubicTo(w * 0.82f, h * 0.62f, w * 0.74f, h * 0.84f, w * 0.58f, h * 0.86f)
                }
                drawPath(
                    hook,
                    color = outline,
                    style = Stroke(width = 4.2f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    hook,
                    color = accent,
                    style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                val shell = Path().apply {
                    moveTo(w * 0.20f, h * 0.48f)
                    cubicTo(w * 0.22f, h * 0.34f, w * 0.48f, h * 0.36f, w * 0.50f, h * 0.54f)
                    cubicTo(w * 0.52f, h * 0.72f, w * 0.34f, h * 0.80f, w * 0.22f, h * 0.68f)
                    close()
                }
                drawPath(shell, color = fill)
                drawPath(shell, color = outline, style = Stroke(width = 2.4f, join = StrokeJoin.Round))
                drawCircle(color = accent, radius = w * 0.05f, center = Offset(w * 0.35f, h * 0.56f))
            } else {
                // Iconic Moondrop stem TWS silhouette (Space Travel 2 / Golden Ages 2).
                val headLeft = w * 0.22f
                val headTop = h * 0.16f
                val headW = w * 0.46f
                val headH = h * 0.38f
                val stemLeft = w * 0.48f
                val stemTop = h * 0.42f
                val stemW = w * 0.19f
                val stemH = h * 0.44f

                // Nozzle tip.
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(w * 0.14f, h * 0.28f),
                    size = Size(w * 0.14f, h * 0.16f),
                    cornerRadius = CornerRadius(w * 0.06f),
                )
                drawRoundRect(
                    color = outline,
                    topLeft = Offset(w * 0.14f, h * 0.28f),
                    size = Size(w * 0.14f, h * 0.16f),
                    cornerRadius = CornerRadius(w * 0.06f),
                    style = Stroke(width = 2.2f),
                )
                // Stem.
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(stemLeft, stemTop),
                    size = Size(stemW, stemH),
                    cornerRadius = CornerRadius(w * 0.07f),
                )
                drawRoundRect(
                    color = outline,
                    topLeft = Offset(stemLeft, stemTop),
                    size = Size(stemW, stemH),
                    cornerRadius = CornerRadius(w * 0.07f),
                    style = Stroke(width = 2.5f),
                )
                // Acoustic chamber head.
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(headLeft, headTop),
                    size = Size(headW, headH),
                    cornerRadius = CornerRadius(w * 0.18f),
                )
                drawRoundRect(
                    color = outline,
                    topLeft = Offset(headLeft, headTop),
                    size = Size(headW, headH),
                    cornerRadius = CornerRadius(w * 0.18f),
                    style = Stroke(width = 2.6f),
                )
                // Accent faceplate trim + touch bar.
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(headLeft + w * 0.08f, headTop + h * 0.08f),
                    size = Size(headW - w * 0.16f, headH - h * 0.16f),
                    cornerRadius = CornerRadius(w * 0.12f),
                    style = Stroke(width = 2.1f),
                )
                drawLine(
                    color = accent,
                    start = Offset(stemLeft + stemW * 0.5f, stemTop + h * 0.12f),
                    end = Offset(stemLeft + stemW * 0.5f, stemTop + stemH - h * 0.09f),
                    strokeWidth = 2.4f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

/**
 * Crisp blueprint-style vector over-ear ANC headphone silhouette (MOONDROP EDGE).
 */
@Composable
fun OverEarHeadphoneIllustration(
    isActive: Boolean,
    modifier: Modifier = Modifier.size(64.dp),
) {
    val accent = if (isActive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    }
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isActive) 0.85f else 0.32f)
    val guide = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 4f), 0f)

        drawLine(guide, Offset(w * 0.5f, h * 0.04f), Offset(w * 0.5f, h * 0.96f), 1.2f, pathEffect = dash)
        drawLine(guide, Offset(w * 0.06f, h * 0.56f), Offset(w * 0.94f, h * 0.56f), 1.2f, pathEffect = dash)

        // Headband arc.
        val band = Path().apply {
            moveTo(w * 0.20f, h * 0.52f)
            cubicTo(w * 0.20f, h * 0.14f, w * 0.80f, h * 0.14f, w * 0.80f, h * 0.52f)
        }
        drawPath(band, color = outline, style = Stroke(width = 3.2f, cap = StrokeCap.Round))
        val innerBand = Path().apply {
            moveTo(w * 0.26f, h * 0.48f)
            cubicTo(w * 0.27f, h * 0.22f, w * 0.73f, h * 0.22f, w * 0.74f, h * 0.48f)
        }
        drawPath(innerBand, color = accent, style = Stroke(width = 1.8f, cap = StrokeCap.Round))

        // Left & right over-ear cups.
        val cupW = w * 0.22f
        val cupH = h * 0.38f
        val cupTop = h * 0.46f
        for (cupLeft in listOf(w * 0.12f, w * 0.66f)) {
            drawRoundRect(
                color = fill,
                topLeft = Offset(cupLeft, cupTop),
                size = Size(cupW, cupH),
                cornerRadius = CornerRadius(w * 0.09f),
            )
            drawRoundRect(
                color = outline,
                topLeft = Offset(cupLeft, cupTop),
                size = Size(cupW, cupH),
                cornerRadius = CornerRadius(w * 0.09f),
                style = Stroke(width = 2.5f),
            )
            drawRoundRect(
                color = accent,
                topLeft = Offset(cupLeft + w * 0.04f, cupTop + h * 0.06f),
                size = Size(cupW - w * 0.08f, cupH - h * 0.12f),
                cornerRadius = CornerRadius(w * 0.05f),
                style = Stroke(width = 1.8f),
            )
        }
    }
}

/**
 * Crisp blueprint-style vector charging case silhouette matching the active model.
 */
@Composable
fun ChargingCaseIllustration(
    profile: FfiDeviceProfile,
    isActive: Boolean,
    modifier: Modifier = Modifier.size(52.dp),
) {
    val accent = if (isActive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    }
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isActive) 0.85f else 0.32f)
    val guide = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 4f), 0f)

        drawLine(guide, Offset(w * 0.5f, h * 0.06f), Offset(w * 0.5f, h * 0.94f), 1.2f, pathEffect = dash)

        if (profile == FfiDeviceProfile.PUDDING) {
            // Smooth pebble charging case with central LED slit.
            val left = w * 0.10f
            val top = h * 0.22f
            val cw = w * 0.80f
            val ch = h * 0.56f
            drawRoundRect(fill, Offset(left, top), Size(cw, ch), CornerRadius(w * 0.26f))
            drawRoundRect(outline, Offset(left, top), Size(cw, ch), CornerRadius(w * 0.26f), style = Stroke(2.6f))
            // Lid seam line.
            drawLine(outline.copy(alpha = 0.65f), Offset(left + 3f, h * 0.52f), Offset(left + cw - 3f, h * 0.52f), 2f)
            // Accent clasp / LED window.
            drawRoundRect(
                color = accent,
                topLeft = Offset(w * 0.36f, h * 0.44f),
                size = Size(w * 0.28f, h * 0.14f),
                cornerRadius = CornerRadius(4f),
                style = Stroke(width = 2.2f),
            )
        } else {
            // Iconic Space Travel 2 / Golden Ages 2 open-top transparent-bay case.
            val left = w * 0.18f
            val top = h * 0.14f
            val cw = w * 0.64f
            val ch = h * 0.72f
            drawRoundRect(fill, Offset(left, top), Size(cw, ch), CornerRadius(w * 0.14f))
            drawRoundRect(outline, Offset(left, top), Size(cw, ch), CornerRadius(w * 0.14f), style = Stroke(2.6f))
            // Upper bay window cutout.
            drawRoundRect(
                color = accent,
                topLeft = Offset(left + w * 0.08f, top + h * 0.08f),
                size = Size(cw - w * 0.16f, h * 0.28f),
                cornerRadius = CornerRadius(w * 0.08f),
                style = Stroke(width = 2.0f),
            )
            // Lower front status bar.
            drawLine(
                color = accent,
                start = Offset(w * 0.36f, h * 0.66f),
                end = Offset(w * 0.64f, h * 0.66f),
                strokeWidth = 3.0f,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Compact horizontal battery progress bar under each Left / Case / Right readout.
 */
@Composable
fun StudioBatteryBar(
    fraction: Float?,
    modifier: Modifier = Modifier,
) {
    val track = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val fillColor = when {
        fraction == null -> Color.Transparent
        fraction <= 0.15f -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(MaterialTheme.shapes.extraSmall)
            .background(track),
    ) {
        if (fraction != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                    .fillMaxHeight()
                    .background(fillColor),
            )
        }
    }
}

/**
 * Crisp rectangular studio segmented bar (replaces chunky rounded M3 pills).
 */
@Composable
fun <T> StudioSegmentedBar(
    items: List<T>,
    selected: T,
    enabled: Boolean,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = LocalJerichoStyle.current
    val borderCol = MaterialTheme.colorScheme.outlineVariant
    val activeBg = MaterialTheme.colorScheme.primary
    val activeFg = MaterialTheme.colorScheme.onPrimary
    val idleFg = MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(style.buttonShape)
            .border(BorderStroke(1.dp, borderCol), style.buttonShape),
    ) {
        items.forEachIndexed { idx, item ->
            val isSelected = item == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (isSelected) activeBg else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(item) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = labelOf(item),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isSelected) activeFg else idleFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (idx < items.lastIndex) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(borderCol.copy(alpha = 0.75f)),
                )
            }
        }
    }
}

/**
 * Live mini EQ curve sparkline rendered from `jericho-core`'s exact biquad response.
 */
@Composable
fun MiniEqSparkline(
    profile: FfiPeqProfile?,
    modifier: Modifier = Modifier
        .width(96.dp)
        .height(26.dp),
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val zeroColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val freqGrid = androidx.compose.runtime.remember {
        List(32) { idx ->
            20.0 * Math.pow(1000.0, idx.toDouble() / 31.0)
        }
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val midY = h * 0.5f

        drawLine(zeroColor, Offset(0f, midY), Offset(w, midY), strokeWidth = 1f)

        val curve = profile?.let { runCatching { computePeqResponseDb(it, freqGrid) }.getOrNull() }
        if (curve == null || curve.size < 2) {
            drawLine(lineColor, Offset(0f, midY), Offset(w, midY), strokeWidth = 2.4f, cap = StrokeCap.Round)
            return@Canvas
        }

        val path = Path()
        val maxDb = 12f
        val stepX = w / (curve.size - 1).coerceAtLeast(1)
        curve.forEachIndexed { i, db ->
            val clamped = db.toFloat().coerceIn(-maxDb, maxDb)
            val x = i * stepX
            val y = midY - (clamped / maxDb) * (h * 0.44f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = lineColor,
            style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
