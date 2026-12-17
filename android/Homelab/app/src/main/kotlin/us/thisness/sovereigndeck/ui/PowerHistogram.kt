package us.thisness.sovereigndeck.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.PowerHistoryResult
import us.thisness.sovereigndeck.data.RoomPlugItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

val PLUG_SERIES_COLORS = listOf(
    Color(0xFF38BDF8), // Cyan (Plug A)
    Color(0xFFF59E0B), // Amber (Plug B)
    Color(0xFF4ADE80), // Emerald (Plug C)
    Color(0xFFA855F7), // Violet (Plug D)
    Color(0xFFFB7185), // Rose (Plug E)
    Color(0xFF2DD4BF), // Teal (Plug F)
)

fun plugColorForIndex(idx: Int): Color = PLUG_SERIES_COLORS[idx % PLUG_SERIES_COLORS.size]

private fun formatBucketLabel(epochSec: Long, hours: Int): String {
    if (epochSec <= 0L) return ""
    val zdt = Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault())
    return when {
        hours >= 72 -> DateTimeFormatter.ofPattern("EEE ha", Locale.US).format(zdt)
        hours >= 36 -> DateTimeFormatter.ofPattern("EEE ha", Locale.US).format(zdt)
        else -> DateTimeFormatter.ofPattern("h:mm a", Locale.US).format(zdt)
    }
}

private fun formatShortAxisTick(epochSec: Long, hours: Int): String {
    if (epochSec <= 0L) return ""
    val zdt = Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault())
    return when {
        hours >= 72 -> DateTimeFormatter.ofPattern("EEE", Locale.US).format(zdt)
        else -> DateTimeFormatter.ofPattern("ha", Locale.US).format(zdt).lowercase(Locale.US)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PowerUsageHistogramCard(
    plugs: List<RoomPlugItem>,
    history: PowerHistoryResult,
    selectedHours: Int,
    selectedPlugEntityId: String?, // null = All Stacked
    utilityRate: Double,
    loading: Boolean,
    onSelectHours: (Int) -> Unit,
    onSelectPlug: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bucketCount = history.roomBuckets.size.coerceAtLeast(1)
    var inspectedIndex by remember(history.bucketStartEpochs, selectedPlugEntityId) {
        mutableIntStateOf(bucketCount - 1)
    }

    val filteredPlugs = remember(plugs, selectedPlugEntityId) {
        if (selectedPlugEntityId == null) plugs
        else plugs.filter { it.entityId == selectedPlugEntityId }
    }

    val totals = remember(history, filteredPlugs, selectedPlugEntityId) {
        if (selectedPlugEntityId == null) {
            history.roomBuckets
        } else {
            val sid = filteredPlugs.firstOrNull()?.powerSensorEntityId?.lowercase(Locale.US)
            sid?.let { history.perSensor[it] } ?: List(bucketCount) { 0.0 }
        }
    }

    val maxBucketW = max(15.0, (totals.maxOrNull() ?: 0.0) * 1.15)
    val avgW = if (totals.isNotEmpty()) totals.average() else 0.0
    val estKwh = (avgW * selectedHours.toDouble()) / 1000.0
    val estCost = estKwh * utilityRate
    val binDurationHrs = selectedHours.toDouble() / bucketCount.toDouble()

    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val avgLineColor = Color(0xFFFFB84D).copy(alpha = 0.8f)
    val highlightBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "POWER USAGE HISTOGRAM",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (loading) {
                            "Loading ${selectedHours}h power telemetry…"
                        } else {
                            String.format(
                                Locale.US,
                                "Avg %s · Peak %s · %.2f kWh ($%.2f)",
                                HomeAssistantClient.formatWatts(avgW),
                                HomeAssistantClient.formatWatts(totals.maxOrNull() ?: 0.0),
                                estKwh,
                                estCost,
                            )
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Time-window selector chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(6 to "6h", 24 to "24h", 48 to "48h", 168 to "7d").forEach { (h, lbl) ->
                    FilterChip(
                        selected = selectedHours == h,
                        onClick = { onSelectHours(h) },
                        label = { Text(lbl, fontWeight = FontWeight.SemiBold) },
                    )
                }
            }

            // Plug filter chips
            if (plugs.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    FilterChip(
                        selected = selectedPlugEntityId == null,
                        onClick = { onSelectPlug(null) },
                        label = { Text("All (Stacked)") },
                    )
                    plugs.forEachIndexed { idx, pl ->
                        val col = plugColorForIndex(idx)
                        FilterChip(
                            selected = selectedPlugEntityId == pl.entityId,
                            onClick = { onSelectPlug(if (selectedPlugEntityId == pl.entityId) null else pl.entityId) },
                            leadingIcon = {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(col))
                            },
                            label = { Text(pl.shortName) },
                        )
                    }
                }
            }

            // Inspected Bar Detail Pill
            val safeIdx = inspectedIndex.coerceIn(0, (totals.size - 1).coerceAtLeast(0))
            val selEpoch = history.bucketStartEpochs.getOrNull(safeIdx) ?: 0L
            val selTotalW = totals.getOrNull(safeIdx) ?: 0.0
            val selKwh = (selTotalW * binDurationHrs) / 1000.0
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (selEpoch > 0L) formatBucketLabel(selEpoch, selectedHours) else "Bucket #${safeIdx + 1}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = String.format(Locale.US, "%s · %.0f Wh", HomeAssistantClient.formatWatts(selTotalW), selKwh * 1000.0),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (selectedPlugEntityId == null && plugs.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            plugs.forEachIndexed { idx, pl ->
                                val sid = pl.powerSensorEntityId?.lowercase(Locale.US)
                                val w = sid?.let { history.perSensor[it]?.getOrNull(safeIdx) } ?: 0.0
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Box(Modifier.size(7.dp).clip(CircleShape).background(plugColorForIndex(idx)))
                                    Text(
                                        text = "${pl.shortName} ${HomeAssistantClient.formatWatts(w)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Interactive Bar Histogram Canvas
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Peak ${HomeAssistantClient.formatWatts(maxBucketW / 1.15)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Tap or scrub bars to inspect",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                        .pointerInput(totals.size) {
                            detectTapGestures { pos ->
                                if (totals.isNotEmpty() && size.width > 0) {
                                    inspectedIndex = ((pos.x / size.width) * totals.size).toInt().coerceIn(0, totals.lastIndex)
                                }
                            }
                        }
                        .pointerInput(totals.size) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                if (totals.isNotEmpty() && size.width > 0) {
                                    inspectedIndex = ((change.position.x / size.width) * totals.size).toInt().coerceIn(0, totals.lastIndex)
                                }
                            }
                        },
                ) {
                    val padH = 8.dp.toPx()
                    val padTop = 10.dp.toPx()
                    val padBot = 8.dp.toPx()
                    val usableW = max(1f, size.width - padH * 2f)
                    val usableH = max(1f, size.height - padTop - padBot)
                    val n = totals.size.coerceAtLeast(1)

                    // Horizontal gridlines (25%, 50%, 75%, 100%)
                    for (step in 1..3) {
                        val gy = padTop + usableH * (step / 4f)
                        drawLine(
                            color = gridColor,
                            start = Offset(padH, gy),
                            end = Offset(size.width - padH, gy),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }

                    val slotW = usableW / n.toFloat()
                    val gap = (slotW * 0.22f).coerceIn(1.5.dp.toPx(), 5.dp.toPx())
                    val barW = max(2f, slotW - gap)

                    for (b in 0 until n) {
                        val x = padH + b * slotW + gap / 2f
                        if (b == safeIdx) {
                            drawRoundRect(
                                color = highlightBg,
                                topLeft = Offset(padH + b * slotW, 2.dp.toPx()),
                                size = Size(slotW, size.height - 4.dp.toPx()),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                            )
                        }

                        if (selectedPlugEntityId == null && plugs.isNotEmpty()) {
                            var yCursor = padTop + usableH
                            plugs.forEachIndexed { pIdx, pl ->
                                val sid = pl.powerSensorEntityId?.lowercase(Locale.US)
                                val w = sid?.let { history.perSensor[it]?.getOrNull(b) } ?: 0.0
                                if (w > 0.1) {
                                    val segH = ((w / maxBucketW).toFloat().coerceIn(0f, 1f)) * usableH
                                    val topY = (yCursor - segH).coerceAtLeast(padTop)
                                    val actualH = max(1.5f, yCursor - topY)
                                    val c = plugColorForIndex(pIdx).copy(alpha = if (b == safeIdx) 1f else 0.85f)
                                    drawRoundRect(
                                        color = c,
                                        topLeft = Offset(x, topY),
                                        size = Size(barW, actualH),
                                        cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                                    )
                                    yCursor = topY
                                }
                            }
                        } else {
                            val w = totals.getOrNull(b) ?: 0.0
                            val pIdx = plugs.indexOfFirst { it.entityId == selectedPlugEntityId }.coerceAtLeast(0)
                            val c = plugColorForIndex(pIdx).copy(alpha = if (b == safeIdx) 1f else 0.82f)
                            val barH = max(if (w > 0.1) 2.5f else 0f, ((w / maxBucketW).toFloat().coerceIn(0f, 1f)) * usableH)
                            if (barH > 0f) {
                                drawRoundRect(
                                    color = c,
                                    topLeft = Offset(x, padTop + usableH - barH),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                                )
                            }
                        }
                    }

                    // Dashed average load line
                    if (avgW > 0.5) {
                        val avgY = padTop + usableH - ((avgW / maxBucketW).toFloat().coerceIn(0f, 1f)) * usableH
                        drawLine(
                            color = avgLineColor,
                            start = Offset(padH, avgY),
                            end = Offset(size.width - padH, avgY),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                        )
                    }
                }

                // X-axis tick labels
                if (history.bucketStartEpochs.size >= 4) {
                    val epochs = history.bucketStartEpochs
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 3.dp, start = 4.dp, end = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatShortAxisTick(epochs.first(), selectedHours), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(formatShortAxisTick(epochs[epochs.size / 3], selectedHours), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(formatShortAxisTick(epochs[(epochs.size * 2) / 3], selectedHours), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Now", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
fun MiniBarHistogram(
    samples: List<Double>,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        if (samples.isEmpty() || size.width <= 1f || size.height <= 1f) return@Canvas
        val padY = 2.dp.toPx()
        val usableH = max(2f, size.height - padY * 2f)
        val scaleMax = max(10.0, (samples.maxOrNull() ?: 0.0) * 1.1)
        val n = samples.size
        val slotW = size.width / n.toFloat()
        val barW = max(1.5f, slotW * 0.72f)
        for (i in 0 until n) {
            val v = samples[i]
            val h = max(if (v > 0.1) 2f else 0.8f, ((v / scaleMax).toFloat().coerceIn(0f, 1f)) * usableH)
            drawRoundRect(
                color = if (v > 0.1) barColor else barColor.copy(alpha = 0.18f),
                topLeft = Offset(i * slotW + (slotW - barW) / 2f, size.height - padY - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
            )
        }
    }
}
