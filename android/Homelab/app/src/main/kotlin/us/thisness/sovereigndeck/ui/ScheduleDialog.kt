package us.thisness.sovereigndeck.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import us.thisness.sovereigndeck.data.HaScheduleItem
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.RoomLightsSnapshot
import java.util.Locale
import kotlin.math.roundToInt

private val ALL_DAYS = listOf(
    "mon" to "M",
    "tue" to "T",
    "wed" to "W",
    "thu" to "Th",
    "fri" to "F",
    "sat" to "Sa",
    "sun" to "Su",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduleEditorDialog(
    initial: HaScheduleItem?,
    snap: RoomLightsSnapshot,
    defaultPlugEntityId: String? = null,
    onDismiss: () -> Unit,
    onSave: (HaScheduleItem) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    val isEdit = initial != null && initial.id.isNotBlank()
    var alias by remember { mutableStateOf(initial?.alias ?: "") }
    var triggerType by remember { mutableStateOf(initial?.triggerType ?: "time") }
    var hour24 by remember { mutableIntStateOf(initial?.timeHour ?: 7) }
    var minute by remember { mutableIntStateOf(initial?.timeMinute ?: 0) }
    var sunOffset by remember { mutableIntStateOf(initial?.sunOffsetMinutes ?: 0) }
    var weekdays by remember { mutableStateOf(initial?.weekdays ?: emptySet()) }

    var targetKind by remember {
        mutableStateOf(
            initial?.targetKind ?: if (defaultPlugEntityId != null) "plugs" else "all_lights",
        )
    }
    var selectedTargets by remember {
        mutableStateOf(
            initial?.targetEntityIds?.toSet()
                ?: if (defaultPlugEntityId != null) setOf(defaultPlugEntityId) else emptySet(),
        )
    }

    var actionKind by remember {
        mutableStateOf(
            initial?.actionKind ?: if (defaultPlugEntityId != null) "plug_off" else "preset",
        )
    }
    var presetId by remember { mutableStateOf(initial?.presetId ?: "cozy") }
    var briPct by remember { mutableFloatStateOf((initial?.brightnessPct ?: 60).toFloat()) }
    var useRgb by remember { mutableStateOf(initial?.useRgb ?: false) }
    var kelvin by remember { mutableFloatStateOf((initial?.kelvin ?: 2800).toFloat()) }
    var rgb by remember { mutableStateOf(initial?.rgb ?: listOf(255, 112, 20)) }
    var transitionSec by remember { mutableFloatStateOf((initial?.transitionSec ?: 0).toFloat()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 20.dp),
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 8.dp,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (isEdit) "Edit 24/7 Schedule" else "New 24/7 Schedule",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Saved as a native Home Assistant automation on your LAN — runs reliably even when Pixel is offline.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("Schedule Name") },
                    placeholder = { Text("e.g. Morning Warm, Sunset Ember, Night Off") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                )

                // Trigger Type
                Text("Trigger", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("time" to "Fixed Time", "sunrise" to "Sunrise", "sunset" to "Sunset").forEach { (k, lbl) ->
                        FilterChip(
                            selected = triggerType == k,
                            onClick = { triggerType = k },
                            label = { Text(lbl) },
                        )
                    }
                }

                if (triggerType == "time") {
                    val isPm = hour24 >= 12
                    val h12 = when {
                        hour24 == 0 -> 12
                        hour24 > 12 -> hour24 - 12
                        else -> hour24
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%d:%02d %s", h12, minute, if (isPm) "PM" else "AM"),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilterChip(
                                        selected = !isPm,
                                        onClick = { if (hour24 >= 12) hour24 -= 12 },
                                        label = { Text("AM") },
                                    )
                                    FilterChip(
                                        selected = isPm,
                                        onClick = { if (hour24 < 12) hour24 += 12 },
                                        label = { Text("PM") },
                                    )
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilledTonalButton(
                                    onClick = { hour24 = (hour24 + 23) % 24 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("−1h") }
                                FilledTonalButton(
                                    onClick = { hour24 = (hour24 + 1) % 24 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("+1h") }
                                FilledTonalButton(
                                    onClick = { minute = (minute + 55) % 60 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("−5m") }
                                FilledTonalButton(
                                    onClick = { minute = (minute + 5) % 60 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("+5m") }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(0, 15, 30, 45).forEach { m ->
                                    FilterChip(
                                        selected = minute == m,
                                        onClick = { minute = m },
                                        label = { Text(String.format(Locale.US, ":%02d", m)) },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Offset from ${if (triggerType == "sunrise") "Sunrise" else "Sunset"}: ${if (sunOffset >= 0) "+${sunOffset}m" else "${sunOffset}m"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(-60, -30, -15, 0, 15, 30, 60).forEach { off ->
                            FilterChip(
                                selected = sunOffset == off,
                                onClick = { sunOffset = off },
                                label = { Text(if (off == 0) "Exact" else if (off > 0) "+${off}m" else "${off}m") },
                            )
                        }
                    }
                }

                // Repeat Days
                Text("Repeat Days", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = weekdays.isEmpty() || weekdays.size == 7,
                        onClick = { weekdays = emptySet() },
                        label = { Text("Every Day") },
                    )
                    FilterChip(
                        selected = weekdays == setOf("mon", "tue", "wed", "thu", "fri"),
                        onClick = { weekdays = setOf("mon", "tue", "wed", "thu", "fri") },
                        label = { Text("Weekdays") },
                    )
                    FilterChip(
                        selected = weekdays == setOf("sat", "sun"),
                        onClick = { weekdays = setOf("sat", "sun") },
                        label = { Text("Weekends") },
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ALL_DAYS.forEach { (code, lbl) ->
                        val active = weekdays.isEmpty() || weekdays.contains(code)
                        FilterChip(
                            selected = active,
                            onClick = {
                                val base = if (weekdays.isEmpty()) ALL_DAYS.map { it.first }.toMutableSet() else weekdays.toMutableSet()
                                if (base.contains(code)) {
                                    if (base.size > 1) base.remove(code)
                                } else {
                                    base.add(code)
                                }
                                weekdays = if (base.size == 7) emptySet() else base
                            },
                            label = { Text(lbl) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                HorizontalDivider()

                // Target Devices
                Text("Target Devices", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = targetKind == "all_lights",
                        onClick = {
                            targetKind = "all_lights"
                            if (actionKind == "plug_on" || actionKind == "plug_off") actionKind = "preset"
                        },
                        label = { Text("All Lights") },
                    )
                    FilterChip(
                        selected = targetKind == "lights",
                        onClick = {
                            targetKind = "lights"
                            if (selectedTargets.none { it.startsWith("light.") }) {
                                selectedTargets = snap.lights.firstOrNull()?.let { setOf(it.entityId) } ?: emptySet()
                            }
                            if (actionKind == "plug_on" || actionKind == "plug_off") actionKind = "preset"
                        },
                        label = { Text("Specific Lights") },
                    )
                    if (snap.plugs.isNotEmpty()) {
                        FilterChip(
                            selected = targetKind == "plugs",
                            onClick = {
                                targetKind = "plugs"
                                if (selectedTargets.none { it.startsWith("switch.") }) {
                                    selectedTargets = snap.plugs.firstOrNull()?.let { setOf(it.entityId) } ?: emptySet()
                                }
                                if (actionKind != "plug_on" && actionKind != "plug_off") actionKind = "plug_off"
                            },
                            label = { Text("Smart Plugs") },
                        )
                    }
                }

                if (targetKind == "lights") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        snap.lightGroups.forEach { g ->
                            FilterChip(
                                selected = selectedTargets.contains(g.entityId),
                                onClick = {
                                    selectedTargets = if (selectedTargets.contains(g.entityId)) {
                                        selectedTargets - g.entityId
                                    } else selectedTargets + g.entityId
                                },
                                label = { Text("${g.friendlyName} (Group)") },
                            )
                        }
                        snap.lights.forEach { l ->
                            FilterChip(
                                selected = selectedTargets.contains(l.entityId),
                                onClick = {
                                    selectedTargets = if (selectedTargets.contains(l.entityId)) {
                                        selectedTargets - l.entityId
                                    } else selectedTargets + l.entityId
                                },
                                label = { Text(l.shortName) },
                            )
                        }
                    }
                } else if (targetKind == "plugs") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        snap.plugs.forEach { p ->
                            FilterChip(
                                selected = selectedTargets.contains(p.entityId),
                                onClick = {
                                    selectedTargets = if (selectedTargets.contains(p.entityId)) {
                                        selectedTargets - p.entityId
                                    } else selectedTargets + p.entityId
                                },
                                label = { Text(p.shortName) },
                            )
                        }
                    }
                }

                HorizontalDivider()

                // Action
                Text("Action", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                if (targetKind == "plugs") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = actionKind == "plug_on",
                            onClick = { actionKind = "plug_on" },
                            label = { Text("Turn ON") },
                        )
                        FilterChip(
                            selected = actionKind == "plug_off",
                            onClick = { actionKind = "plug_off" },
                            label = { Text("Turn OFF") },
                        )
                    }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = actionKind == "preset",
                            onClick = { actionKind = "preset" },
                            label = { Text("Scene Preset") },
                        )
                        FilterChip(
                            selected = actionKind == "custom_light",
                            onClick = { actionKind = "custom_light" },
                            label = { Text("Custom Color") },
                        )
                        FilterChip(
                            selected = actionKind == "lights_off",
                            onClick = { actionKind = "lights_off" },
                            label = { Text("Turn Off") },
                        )
                    }

                    if (actionKind == "preset") {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HomeAssistantClient.PRESETS.forEach { p ->
                                FilterChip(
                                    selected = presetId == p.id,
                                    onClick = { presetId = p.id },
                                    label = { Text("${p.label} (${p.subtitle})") },
                                )
                            }
                        }
                    } else if (actionKind == "custom_light") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Brightness", style = MaterialTheme.typography.labelMedium)
                            Text("${briPct.roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(value = briPct, onValueChange = { briPct = it }, valueRange = 1f..100f)

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !useRgb, onClick = { useRgb = false }, label = { Text("White (Kelvin)") })
                            FilterChip(selected = useRgb, onClick = { useRgb = true }, label = { Text("RGB Color") })
                        }

                        if (!useRgb) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Warmth", style = MaterialTheme.typography.labelMedium)
                                Text("${kelvin.roundToInt()}K", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                            KelvinGradientSlider(
                                kelvin = kelvin,
                                onKelvinChange = { kelvin = it },
                                onKelvinFinished = { kelvin = it.toFloat() },
                            )
                        } else {
                            RgbColorPickerPanel(
                                initialRgb = rgb,
                                onApplyRgb = { rgb = it },
                                applyButtonLabel = "Use Color",
                                autoApplyOnRelease = true,
                            )
                        }
                    }

                    // Gentle Fade Transition
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Fade Transition", style = MaterialTheme.typography.labelMedium)
                        Text(
                            if (transitionSec.roundToInt() == 0) "Instant" else "${transitionSec.roundToInt()}s",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(value = transitionSec, onValueChange = { transitionSec = it }, valueRange = 0f..60f)
                }

                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isEdit && onDelete != null) {
                        OutlinedButton(
                            onClick = { onDelete(initial.id) },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            Text("Delete")
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            val built = HaScheduleItem(
                                id = initial?.id ?: "",
                                entityId = initial?.entityId ?: "",
                                alias = alias.trim().ifBlank {
                                    val trig = when (triggerType) {
                                        "sunrise" -> "Sunrise"
                                        "sunset" -> "Sunset"
                                        else -> String.format(Locale.US, "%02d:%02d", hour24, minute)
                                    }
                                    val act = when (actionKind) {
                                        "preset" -> presetId.replaceFirstChar { it.uppercase() }
                                        "lights_off" -> "Lights Off"
                                        "plug_on" -> "Plug ON"
                                        "plug_off" -> "Plug OFF"
                                        else -> "Custom Lights"
                                    }
                                    "$act ($trig)"
                                },
                                enabled = initial?.enabled ?: true,
                                triggerType = triggerType,
                                timeHour = hour24,
                                timeMinute = minute,
                                sunOffsetMinutes = sunOffset,
                                weekdays = weekdays,
                                targetKind = targetKind,
                                targetEntityIds = selectedTargets.toList(),
                                actionKind = actionKind,
                                presetId = presetId,
                                brightnessPct = briPct.roundToInt().coerceIn(1, 100),
                                useRgb = useRgb,
                                kelvin = kelvin.roundToInt().coerceIn(2800, 6600),
                                rgb = rgb,
                                transitionSec = transitionSec.roundToInt().coerceIn(0, 60),
                            )
                            onSave(built)
                        },
                    ) {
                        Text("Save Schedule")
                    }
                }
            }
        }
    }
}
