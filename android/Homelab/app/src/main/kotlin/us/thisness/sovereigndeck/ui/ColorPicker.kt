package us.thisness.sovereigndeck.ui

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import us.thisness.sovereigndeck.data.ColorSwatchSpec
import us.thisness.sovereigndeck.data.HomeAssistantClient
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

fun kelvinToColor(kelvin: Int): Color {
    val temp = kelvin.coerceIn(1800, 9000) / 100.0
    val r: Double
    val g: Double
    val b: Double
    if (temp <= 66.0) {
        r = 255.0
        g = (99.4708025861 * ln(temp) - 161.1195681661).coerceIn(0.0, 255.0)
        b = if (temp <= 19.0) 0.0 else (138.5177312231 * ln(temp - 10.0) - 305.0447927307).coerceIn(0.0, 255.0)
    } else {
        r = (329.698727446 * (temp - 60.0).pow(-0.1332047592)).coerceIn(0.0, 255.0)
        g = (288.1221695283 * (temp - 60.0).pow(-0.0755148492)).coerceIn(0.0, 255.0)
        b = 255.0
    }
    return Color(r.roundToInt(), g.roundToInt(), b.roundToInt())
}

fun rgbToHsv(rgb: List<Int>?): FloatArray {
    val hsv = FloatArray(3)
    val r = rgb?.getOrNull(0)?.coerceIn(0, 255) ?: 255
    val g = rgb?.getOrNull(1)?.coerceIn(0, 255) ?: 112
    val b = rgb?.getOrNull(2)?.coerceIn(0, 255) ?: 20
    AndroidColor.RGBToHSV(r, g, b, hsv)
    return hsv
}

fun hsvToRgbList(hue: Float, sat: Float, value: Float = 1f): List<Int> {
    val c = AndroidColor.HSVToColor(floatArrayOf(hue.coerceIn(0f, 360f), sat.coerceIn(0f, 1f), value.coerceIn(0.1f, 1f)))
    return listOf(AndroidColor.red(c), AndroidColor.green(c), AndroidColor.blue(c))
}

fun rgbListToColor(rgb: List<Int>?, fallbackKelvin: Int = 2800): Color {
    if (rgb != null && rgb.size >= 3) {
        return Color(rgb[0].coerceIn(0, 255), rgb[1].coerceIn(0, 255), rgb[2].coerceIn(0, 255))
    }
    return kelvinToColor(fallbackKelvin)
}

fun rgbListToHex(rgb: List<Int>): String = String.format(
    Locale.US,
    "#%02X%02X%02X",
    rgb.getOrElse(0) { 255 }.coerceIn(0, 255),
    rgb.getOrElse(1) { 112 }.coerceIn(0, 255),
    rgb.getOrElse(2) { 20 }.coerceIn(0, 255),
)

@Composable
fun ToneSwatchRow(
    onSelectSwatch: (ColorSwatchSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        HomeAssistantClient.COLOR_SWATCHES.take(8).forEach { sw ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectSwatch(sw) }
                    .padding(horizontal = 2.dp, vertical = 2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(sw.hexColor))
                        .border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = sw.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun GradientTrackBar(
    fraction: Float,
    brush: Brush,
    thumbColor: Color,
    onFractionChange: (Float) -> Unit,
    onChangeFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var latest by remember(fraction) { mutableFloatStateOf(fraction.coerceIn(0f, 1f)) }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    val f = (pos.x / size.width.toFloat()).coerceIn(0f, 1f)
                    latest = f
                    onFractionChange(f)
                    onChangeFinished(f)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = { onChangeFinished(latest) },
                    onDragCancel = { onChangeFinished(latest) },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        latest = f
                        onFractionChange(f)
                    },
                )
            },
    ) {
        val barH = 14.dp.toPx()
        val top = (size.height - barH) / 2f
        val r = barH / 2f
        drawRoundRect(
            brush = brush,
            topLeft = Offset(0f, top),
            size = androidx.compose.ui.geometry.Size(size.width, barH),
            cornerRadius = CornerRadius(r, r),
        )
        val cx = (latest * size.width).coerceIn(12.dp.toPx(), size.width - 12.dp.toPx())
        val cy = size.height / 2f
        drawCircle(color = Color.Black.copy(alpha = 0.35f), radius = 12.dp.toPx(), center = Offset(cx, cy + 1.dp.toPx()))
        drawCircle(color = thumbColor, radius = 11.dp.toPx(), center = Offset(cx, cy))
        drawCircle(color = Color.White, radius = 11.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 2.5.dp.toPx()))
    }
}

@Composable
fun KelvinGradientSlider(
    kelvin: Float,
    minKelvin: Float = 2800f,
    maxKelvin: Float = 6600f,
    onKelvinChange: (Float) -> Unit,
    onKelvinFinished: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val span = (maxKelvin - minKelvin).coerceAtLeast(100f)
    val frac = ((kelvin - minKelvin) / span).coerceIn(0f, 1f)
    val brush = remember {
        Brush.horizontalGradient(
            listOf(
                Color(0xFFFF9B3D),
                Color(0xFFFFC978),
                Color(0xFFFFF4E0),
                Color(0xFFE5F2FF),
                Color(0xFFA8D8FF),
            ),
        )
    }
    GradientTrackBar(
        fraction = frac,
        brush = brush,
        thumbColor = kelvinToColor(kelvin.roundToInt()),
        onFractionChange = { f -> onKelvinChange(minKelvin + f * span) },
        onChangeFinished = { f -> onKelvinFinished((minKelvin + f * span).roundToInt().coerceIn(minKelvin.toInt(), maxKelvin.toInt())) },
        modifier = modifier,
    )
}

@Composable
fun RgbColorPickerPanel(
    initialRgb: List<Int>?,
    onApplyRgb: (List<Int>) -> Unit,
    applyButtonLabel: String = "Apply Color",
    autoApplyOnRelease: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val initHsv = remember(initialRgb) { rgbToHsv(initialRgb) }
    var hue by remember(initialRgb) { mutableFloatStateOf(initHsv[0]) }
    var sat by remember(initialRgb) { mutableFloatStateOf(initHsv[1].coerceIn(0.08f, 1f)) }

    val curRgb = hsvToRgbList(hue, sat, 1f)
    val curColor = rgbListToColor(curRgb)
    val pureHueColor = rgbListToColor(hsvToRgbList(hue, 1f, 1f))

    val hueBrush = remember {
        Brush.horizontalGradient(
            listOf(
                Color(0xFFFF0000),
                Color(0xFFFFFF00),
                Color(0xFF00FF00),
                Color(0xFF00FFFF),
                Color(0xFF0000FF),
                Color(0xFFFF00FF),
                Color(0xFFFF0000),
            ),
        )
    }
    val satBrush = Brush.horizontalGradient(listOf(Color.White, pureHueColor))

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(curColor)
                        .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape),
                )
                Column {
                    Text(
                        text = rgbListToHex(curRgb),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "RGB ${curRgb[0]}, ${curRgb[1]}, ${curRgb[2]} · ${hue.roundToInt()}° ${(sat * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FilledTonalButton(onClick = { onApplyRgb(curRgb) }) {
                Text(applyButtonLabel)
            }
        }

        Column {
            Text("Hue", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            GradientTrackBar(
                fraction = (hue / 360f).coerceIn(0f, 1f),
                brush = hueBrush,
                thumbColor = pureHueColor,
                onFractionChange = { f -> hue = (f * 360f).coerceIn(0f, 359.5f) },
                onChangeFinished = { f ->
                    hue = (f * 360f).coerceIn(0f, 359.5f)
                    if (autoApplyOnRelease) onApplyRgb(hsvToRgbList(hue, sat, 1f))
                },
            )
        }

        Column {
            Text("Saturation", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            GradientTrackBar(
                fraction = sat.coerceIn(0f, 1f),
                brush = satBrush,
                thumbColor = curColor,
                onFractionChange = { f -> sat = f.coerceIn(0.05f, 1f) },
                onChangeFinished = { f ->
                    sat = f.coerceIn(0.05f, 1f)
                    if (autoApplyOnRelease) onApplyRgb(hsvToRgbList(hue, sat, 1f))
                },
            )
        }
    }
}
