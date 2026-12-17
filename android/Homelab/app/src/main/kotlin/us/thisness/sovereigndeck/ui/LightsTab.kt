package us.thisness.sovereigndeck.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.data.HaScheduleItem
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.RoomLightItem
import us.thisness.sovereigndeck.data.RoomLightsSnapshot
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.widgets.WidgetRefresher
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LightsModuleContent(
    snap: RoomLightsSnapshot,
    schedules: List<HaScheduleItem>,
    onSnapUpdated: (RoomLightsSnapshot) -> Unit,
    onSchedulesReload: () -> Unit,
    onStatusMessage: (String) -> Unit,
    onJumpToPlugs: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var brightness by remember(snap.avgBrightnessPct) { mutableFloatStateOf(snap.avgBrightnessPct.coerceIn(1, 100).toFloat()) }
    var kelvin by remember(snap.avgKelvin) { mutableFloatStateOf(snap.avgKelvin.coerceIn(2800, 6600).toFloat()) }
    var showColorPicker by remember { mutableStateOf(snap.colorMode == "rgb") }
    var expandedLightId by remember { mutableStateOf<String?>(null) }
    var editingSchedule by remember { mutableStateOf<HaScheduleItem?>(null) }
    var showNewScheduleDialog by remember { mutableStateOf(false) }

    val activeColor = remember(snap.anyOn, snap.colorMode, snap.masterRgb, snap.avgKelvin) {
        if (!snap.anyOn) Color(0xFF475569)
        else if (snap.colorMode == "rgb" && snap.masterRgb != null) rgbListToColor(snap.masterRgb, snap.avgKelvin)
        else kelvinToColor(snap.avgKelvin)
    }

    // Cross-Domain Quick Scenes Strip (Lights + Plugs + Displays + Sonos in 1 tap)
    var runningScene by remember { mutableStateOf("") }
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Quick Room Scenes", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text("Lights · Plugs · Desk", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    enabled = runningScene.isEmpty(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    onClick = {
                        runningScene = "focus"
                        scope.launch {
                            val m = SovereignClient.runCrossDomainScene(ctx, "focus")
                            onSnapUpdated(HomeAssistantClient.refreshLights(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                            onStatusMessage(m)
                            runningScene = ""
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Bolt, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Focus", maxLines = 1, softWrap = false)
                }
                FilledTonalButton(
                    enabled = runningScene.isEmpty(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    onClick = {
                        runningScene = "wind_down"
                        scope.launch {
                            val m = SovereignClient.runCrossDomainScene(ctx, "wind_down")
                            onSnapUpdated(HomeAssistantClient.refreshLights(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                            onStatusMessage(m)
                            runningScene = ""
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Bedtime, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Wind Down", maxLines = 1, softWrap = false)
                }
                FilledTonalButton(
                    enabled = runningScene.isEmpty(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    onClick = {
                        runningScene = "all_off"
                        scope.launch {
                            val m = SovereignClient.runCrossDomainScene(ctx, "all_off")
                            onSnapUpdated(HomeAssistantClient.refreshLights(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                            onStatusMessage(m)
                            runningScene = ""
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("All Off", maxLines = 1, softWrap = false)
                }
            }
        }
    }

    // Master Lighting Control Card
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(activeColor.copy(alpha = 0.22f))
                            .border(2.dp, activeColor, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Lightbulb, null, tint = activeColor, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Room Lights", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (snap.hasPlugs) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.clickable(onClick = onJumpToPlugs),
                                ) {
                                    Text(
                                        text = "⚡ ${HomeAssistantClient.formatWatts(snap.totalPowerWatts)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            text = when {
                                !snap.hasToken -> "Home Assistant token not set (see Hub)"
                                !snap.online -> "Home Assistant unreachable"
                                !snap.anyOn -> "All ${snap.totalCount} bulbs off"
                                snap.colorMode == "rgb" && snap.masterRgb != null ->
                                    "${snap.onCount}/${snap.totalCount} on · ${snap.avgBrightnessPct}% · RGB ${rgbListToHex(snap.masterRgb)}"
                                else -> "${snap.onCount}/${snap.totalCount} on · ${snap.avgBrightnessPct}% · ${snap.avgKelvin}K"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            onStatusMessage(HomeAssistantClient.toggleAll(ctx))
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (snap.anyOn) "Off" else "On")
                }
            }

            // 6 Scene Presets in clean symmetric 3x2 grid
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HomeAssistantClient.PRESETS.chunked(3).forEach { rowPresets ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowPresets.forEach { preset ->
                            FilterChip(
                                selected = snap.activePreset == preset.id,
                                onClick = {
                                    scope.launch {
                                        onStatusMessage(HomeAssistantClient.applyPreset(ctx, preset.id))
                                        onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                        WidgetRefresher.updateAllWidgets(ctx)
                                    }
                                },
                                label = {
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        Text(preset.label, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // Master Brightness
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Brightness", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Text("${brightness.roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = brightness,
                    onValueChange = { brightness = it },
                    valueRange = 1f..100f,
                    onValueChangeFinished = {
                        val pct = brightness.roundToInt().coerceIn(1, 100)
                        scope.launch {
                            onStatusMessage(HomeAssistantClient.setAllBrightness(ctx, pct))
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                )
            }

            // Master Warmth Gradient Bar
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("White Temperature", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Text("${kelvin.roundToInt()}K", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                KelvinGradientSlider(
                    kelvin = kelvin,
                    onKelvinChange = { kelvin = it },
                    onKelvinFinished = { k ->
                        scope.launch {
                            onStatusMessage(HomeAssistantClient.setAllKelvin(ctx, k))
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                )
            }

            // Quick Tone & Color Swatches
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Color & Tone Swatches", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FilterChip(
                        selected = showColorPicker,
                        onClick = { showColorPicker = !showColorPicker },
                        leadingIcon = { Icon(Icons.Rounded.Palette, null, Modifier.size(16.dp)) },
                        label = { Text(if (showColorPicker) "Hide Picker" else "RGB Picker") },
                    )
                }
                ToneSwatchRow(
                    onSelectSwatch = { sw ->
                        scope.launch {
                            onStatusMessage(HomeAssistantClient.applySwatch(ctx, sw.id))
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                )
            }

            // Full Interactive RGB Color Picker (All Lights)
            AnimatedVisibility(visible = showColorPicker) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    RgbColorPickerPanel(
                        initialRgb = snap.masterRgb,
                        onApplyRgb = { rgb ->
                            scope.launch {
                                onStatusMessage(HomeAssistantClient.setAllRgb(ctx, rgb[0], rgb[1], rgb[2]))
                                onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                WidgetRefresher.updateAllWidgets(ctx)
                            }
                        },
                        applyButtonLabel = "Set All RGB",
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            // Light Groups strip
            if (snap.lightGroups.isNotEmpty()) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    snap.lightGroups.forEach { grp ->
                        FilterChip(
                            selected = grp.isOn,
                            onClick = {
                                scope.launch {
                                    onStatusMessage(HomeAssistantClient.setGroupToggle(ctx, grp.entityId, !grp.isOn))
                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                    WidgetRefresher.updateAllWidgets(ctx)
                                }
                            },
                            label = { Text(grp.friendlyName, fontWeight = FontWeight.SemiBold) },
                        )
                    }
                }
            }
        }
    }

    // Per-Bulb Control + Color + Hardware Config Cards
    if (snap.lights.isNotEmpty()) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Individual Bulbs & Config", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                snap.lights.forEachIndexed { idx, light ->
                    if (idx > 0) HorizontalDivider()
                    SingleBulbCard(
                        light = light,
                        expanded = expandedLightId == light.entityId,
                        onToggleExpand = {
                            expandedLightId = if (expandedLightId == light.entityId) null else light.entityId
                        },
                        onSnapUpdated = onSnapUpdated,
                        onStatusMessage = onStatusMessage,
                    )
                }
            }
        }
    }

    // Native 24/7 Home Assistant Schedules Card
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Schedule, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Column {
                        Text("Schedules (24/7 HA)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${schedules.size} automation(s) on Home Assistant",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Button(onClick = { showNewScheduleDialog = true }) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New")
                }
            }

            if (schedules.isEmpty()) {
                Text(
                    text = "No light or plug schedules yet. Tap a 1-click template or + New to create a 24/7 Home Assistant schedule:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AssistChip(
                        onClick = {
                            editingSchedule = HaScheduleItem(
                                id = "",
                                alias = "Morning Wake-Up",
                                triggerType = "time",
                                timeHour = 7,
                                timeMinute = 30,
                                targetKind = "all_lights",
                                actionKind = "preset",
                                presetId = "cozy",
                                transitionSec = 30,
                            )
                        },
                        label = { Text("🌅 7:30 AM Cozy") },
                    )
                    AssistChip(
                        onClick = {
                            editingSchedule = HaScheduleItem(
                                id = "",
                                alias = "Sunset Ember",
                                triggerType = "sunset",
                                sunOffsetMinutes = 0,
                                targetKind = "all_lights",
                                actionKind = "preset",
                                presetId = "ember",
                                transitionSec = 15,
                            )
                        },
                        label = { Text("🌇 Sunset Ember") },
                    )
                    AssistChip(
                        onClick = {
                            editingSchedule = HaScheduleItem(
                                id = "",
                                alias = "Night Lights Off",
                                triggerType = "time",
                                timeHour = 23,
                                timeMinute = 30,
                                targetKind = "all_lights",
                                actionKind = "lights_off",
                                transitionSec = 10,
                            )
                        },
                        label = { Text("🌙 11:30 PM Off") },
                    )
                }
            } else {
                schedules.forEach { sched ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sched.alias, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "${sched.triggerLabel()} · ${sched.daysLabel()}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = sched.actionLabel(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        onStatusMessage(HomeAssistantClient.triggerScheduleNow(ctx, sched.entityId))
                                        onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                        WidgetRefresher.updateAllWidgets(ctx)
                                    }
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Run Now", modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = { editingSchedule = sched },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit", modifier = Modifier.size(18.dp))
                            }
                            Switch(
                                checked = sched.enabled,
                                onCheckedChange = { checked ->
                                    scope.launch {
                                        onStatusMessage(HomeAssistantClient.toggleSchedule(ctx, sched.entityId, checked))
                                        onSchedulesReload()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNewScheduleDialog || editingSchedule != null) {
        ScheduleEditorDialog(
            initial = editingSchedule,
            snap = snap,
            onDismiss = {
                showNewScheduleDialog = false
                editingSchedule = null
            },
            onSave = { item ->
                scope.launch {
                    val (ok, msg) = HomeAssistantClient.saveSchedule(ctx, item)
                    onStatusMessage(msg)
                    if (ok) {
                        showNewScheduleDialog = false
                        editingSchedule = null
                        onSchedulesReload()
                    }
                }
            },
            onDelete = { id ->
                scope.launch {
                    val (ok, msg) = HomeAssistantClient.deleteSchedule(ctx, id)
                    onStatusMessage(msg)
                    if (ok) {
                        editingSchedule = null
                        onSchedulesReload()
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SingleBulbCard(
    light: RoomLightItem,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSnapUpdated: (RoomLightsSnapshot) -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bri by remember(light.entityId, light.brightnessPct) { mutableFloatStateOf(light.brightnessPct.coerceIn(1, 100).toFloat()) }
    var bulbK by remember(light.entityId, light.kelvin) { mutableFloatStateOf(light.kelvin.coerceIn(light.minKelvin, light.maxKelvin).toFloat()) }
    var fadeMs by remember(light.entityId, light.defaultFadeMs) { mutableFloatStateOf(light.defaultFadeMs.coerceIn(0, 5000).toFloat()) }

    val dotColor = if (!light.isOn) {
        Color(0xFF475569)
    } else if (light.colorMode == "rgb" && light.rgbColor != null) {
        rgbListToColor(light.rgbColor, light.kelvin)
    } else {
        kelvinToColor(light.kelvin)
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleExpand),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
                Column {
                    Text(light.shortName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = when {
                            !light.isAvailable -> "Offline"
                            !light.isOn -> "Off"
                            light.colorMode == "rgb" && light.rgbColor != null ->
                                "${bri.roundToInt()}% · RGB ${rgbListToHex(light.rgbColor)}"
                            else -> "${bri.roundToInt()}% · ${light.kelvin}K"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onToggleExpand) {
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = "Bulb Details")
            }
            Switch(
                checked = light.isOn,
                enabled = light.isAvailable,
                onCheckedChange = { checked ->
                    scope.launch {
                        onStatusMessage(
                            HomeAssistantClient.setSingleLight(
                                ctx,
                                light.entityId,
                                checked,
                                if (checked) bri.roundToInt().coerceIn(1, 100) else null,
                            ),
                        )
                        onSnapUpdated(HomeAssistantClient.readCached(ctx))
                        WidgetRefresher.updateAllWidgets(ctx)
                    }
                },
            )
        }

        Slider(
            value = bri,
            onValueChange = { bri = it },
            valueRange = 1f..100f,
            onValueChangeFinished = {
                val pct = bri.roundToInt().coerceIn(1, 100)
                scope.launch {
                    onStatusMessage(HomeAssistantClient.setSingleLight(ctx, light.entityId, true, pct))
                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                    WidgetRefresher.updateAllWidgets(ctx)
                }
            },
        )

        AnimatedVisibility(visible = expanded) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Per-bulb Kelvin
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Warmth", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            Text("${bulbK.roundToInt()}K", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        KelvinGradientSlider(
                            kelvin = bulbK,
                            minKelvin = light.minKelvin.toFloat(),
                            maxKelvin = light.maxKelvin.toFloat(),
                            onKelvinChange = { bulbK = it },
                            onKelvinFinished = { k ->
                                scope.launch {
                                    onStatusMessage(HomeAssistantClient.setSingleLightColor(ctx, light.entityId, kelvin = k))
                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                    WidgetRefresher.updateAllWidgets(ctx)
                                }
                            },
                        )
                    }

                    // Per-bulb RGB picker
                    if (light.supportsRgb) {
                        RgbColorPickerPanel(
                            initialRgb = light.rgbColor,
                            onApplyRgb = { rgb ->
                                scope.launch {
                                    onStatusMessage(HomeAssistantClient.setSingleLightColor(ctx, light.entityId, rgb = rgb))
                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                    WidgetRefresher.updateAllWidgets(ctx)
                                }
                            },
                            applyButtonLabel = "Set ${light.shortName}",
                        )
                    }

                    // Effects
                    if (light.effectList.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Effect", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                light.effectList.forEach { eff ->
                                    FilterChip(
                                        selected = light.effect.equals(eff, ignoreCase = true),
                                        onClick = {
                                            scope.launch {
                                                onStatusMessage(HomeAssistantClient.setSingleLightColor(ctx, light.entityId, effect = eff))
                                                onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                            }
                                        },
                                        label = { Text(eff) },
                                    )
                                }
                            }
                        }
                    }

                    // Hardware Config (ESPHome Default Fade + Power-On State)
                    if (!light.defaultFadeEntityId.isNullOrBlank() || !light.powerOnStateEntityId.isNullOrBlank()) {
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Tune, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("ESPHome Hardware Config", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                        if (!light.defaultFadeEntityId.isNullOrBlank()) {
                            Column {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Default Fade", style = MaterialTheme.typography.labelSmall)
                                    Text("${fadeMs.roundToInt()} ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Slider(
                                    value = fadeMs,
                                    onValueChange = { fadeMs = it },
                                    valueRange = 0f..5000f,
                                    onValueChangeFinished = {
                                        val step50 = ((fadeMs / 50f).roundToInt() * 50).toDouble()
                                        scope.launch {
                                            onStatusMessage(HomeAssistantClient.setNumberValue(ctx, light.defaultFadeEntityId, step50))
                                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                        }
                                    },
                                )
                            }
                        }
                        if (!light.powerOnStateEntityId.isNullOrBlank() && light.powerOnStateOptions.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Power-On State", style = MaterialTheme.typography.labelSmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    light.powerOnStateOptions.forEach { opt ->
                                        FilterChip(
                                            selected = light.powerOnState == opt,
                                            onClick = {
                                                scope.launch {
                                                    onStatusMessage(HomeAssistantClient.setSelectOption(ctx, light.powerOnStateEntityId, opt))
                                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                                }
                                            },
                                            label = { Text(opt) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
