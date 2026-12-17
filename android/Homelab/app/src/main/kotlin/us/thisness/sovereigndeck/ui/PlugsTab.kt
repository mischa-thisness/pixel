package us.thisness.sovereigndeck.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.data.HaLogbookEntry
import us.thisness.sovereigndeck.data.HaScheduleItem
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.PowerHistoryResult
import us.thisness.sovereigndeck.data.RoomLightsSnapshot
import us.thisness.sovereigndeck.data.RoomPlugItem
import us.thisness.sovereigndeck.widgets.WidgetRefresher
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private fun formatCountdown(sec: Int): String {
    if (sec >= 3600) {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        return if (m > 0) String.format(Locale.US, "%dh%02dm", h, m) else "${h}h"
    }
    return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlugsModuleContent(
    snap: RoomLightsSnapshot,
    history: PowerHistoryResult,
    historyHours: Int,
    historyLoading: Boolean,
    onSelectHistoryHours: (Int) -> Unit,
    onSnapUpdated: (RoomLightsSnapshot) -> Unit,
    onSchedulesReload: () -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedPlugFilter by remember { mutableStateOf<String?>(null) }
    var expandedPlugId by remember { mutableStateOf<String?>(null) }
    var rebootingIds by remember { mutableStateOf(emptySet<String>()) }
    val plugTimers = remember { mutableStateMapOf<String, Int>() }
    var schedulingPlugId by remember { mutableStateOf<String?>(null) }
    var showEntitiesExplorer by remember { mutableStateOf(false) }
    var showLogbook by remember { mutableStateOf(false) }
    var logbook by remember { mutableStateOf<List<HaLogbookEntry>>(emptyList()) }
    var loadingLogbook by remember { mutableStateOf(false) }

    // 1-second local countdown ticker for per-plug auto-off timers
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            if (plugTimers.isNotEmpty()) {
                val expired = mutableListOf<String>()
                plugTimers.keys.toList().forEach { eid ->
                    val rem = plugTimers[eid] ?: 0
                    if (rem <= 1) expired.add(eid) else plugTimers[eid] = rem - 1
                }
                expired.forEach { eid ->
                    plugTimers.remove(eid)
                    val plug = snap.plugs.firstOrNull { it.entityId == eid && it.isOn }
                    if (plug != null && !snap.isLocked(eid)) {
                        scope.launch {
                            onStatusMessage("Timer expired · ${plug.shortName} -> ${HomeAssistantClient.setSinglePlug(ctx, eid, false)}")
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    }
                }
            }
        }
    }

    val peakToday = max(history.peakWatts, snap.totalPowerWatts)
    val barColor = when {
        snap.circuitLoadRatio >= 0.85f -> MaterialTheme.colorScheme.error
        snap.circuitLoadRatio >= 0.60f -> Color(0xFFFFB84D)
        else -> Color(0xFF4CDF7A)
    }

    // Room Live Draw Hero Card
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
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Bolt, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Text("ROOM LIVE DRAW", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = HomeAssistantClient.formatWatts(snap.totalPowerWatts),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f A", snap.totalCurrentAmps),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    Text(
                        text = String.format(Locale.US, "%.2f kWh · $%.2f today · %d/%d plugs on", snap.totalDailyEnergyKwh, snap.dailyCostUsd, snap.plugsOnCount, snap.plugsTotalCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                onStatusMessage(HomeAssistantClient.toggleUnlockedPlugs(ctx))
                                onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                WidgetRefresher.updateAllWidgets(ctx)
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (snap.unlockedOnPlugsCount > 0) "All Off" else "All On")
                    }
                    Text(
                        text = if (snap.lineVoltageVolts > 50.0) String.format(Locale.US, "%.1f V · Peak %s", snap.lineVoltageVolts, HomeAssistantClient.formatWatts(peakToday))
                        else "Peak ${HomeAssistantClient.formatWatts(peakToday)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF4CDF7A),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = String.format(Locale.US, "~$%.2f/mo @ $%.3f/kWh", snap.monthlyProjectedUsd, snap.utilityRatePerKwh),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFFB84D),
                    )
                }
            }

            // 15A Circuit Headroom Bar
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("15A Circuit Headroom", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = String.format(Locale.US, "%.0f / %.0f W (%.0f%%)", snap.totalPowerWatts, snap.circuitLimitWatts, snap.circuitLoadRatio * 100f),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { snap.circuitLoadRatio },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }

            // Global Plug Controls
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AssistChip(
                    onClick = {
                        scope.launch {
                            onStatusMessage(HomeAssistantClient.vampireOffPlugs(ctx, idleThresholdWatts = 5.0))
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                    label = { Text("⚡ Vampire Off (<5W)", fontWeight = FontWeight.SemiBold) },
                )
                FilterChip(
                    selected = snap.plugLedsDimmed,
                    onClick = {
                        scope.launch {
                            val mode = if (snap.plugLedsDimmed) "on" else "off"
                            onStatusMessage(HomeAssistantClient.setPlugLedsMode(ctx, mode))
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                        }
                    },
                    label = { Text(if (snap.plugLedsDimmed) "Plug LEDs: Blackout" else "Plug LEDs: On") },
                )
                FilterChip(
                    selected = snap.nightBlackoutPlugLeds,
                    onClick = {
                        val enabled = HomeAssistantClient.toggleNightBlackoutSync(ctx)
                        onSnapUpdated(HomeAssistantClient.readCached(ctx))
                        onStatusMessage(if (enabled) "Night scene auto-blacks out plug LEDs" else "Plug LEDs manual")
                    },
                    label = { Text(if (snap.nightBlackoutPlugLeds) "Night LED: Auto-Off" else "Night LED: Manual") },
                )
            }
        }
    }

    // Interactive Multi-Window Stacked Power Usage Histogram!
    PowerUsageHistogramCard(
        plugs = snap.plugs,
        history = history,
        selectedHours = historyHours,
        selectedPlugEntityId = selectedPlugFilter,
        utilityRate = snap.utilityRatePerKwh,
        loading = historyLoading,
        onSelectHours = onSelectHistoryHours,
        onSelectPlug = { selectedPlugFilter = it },
    )

    // Individual Smart Plugs + Hardware Config Cards
    if (snap.plugs.isEmpty()) {
        Card(shape = RoundedCornerShape(22.dp)) {
            Text(
                text = if (!snap.hasToken) "Configure Home Assistant token in Hub tab to discover smart plugs."
                else "No power-monitoring smart plugs discovered.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    } else {
        snap.plugs.forEachIndexed { idx, plug ->
            val locked = snap.isLocked(plug.entityId)
            val rebooting = rebootingIds.contains(plug.entityId)
            val remTimer = plugTimers[plug.entityId] ?: 0
            val seriesColor = plugColorForIndex(idx)
            val plugSamples = remember(history.perSensor, plug.powerSensorEntityId, plug.powerWatts) {
                val base = plug.powerSensorEntityId?.lowercase(Locale.US)?.let { history.perSensor[it] } ?: List(24) { 0.0 }
                val mut = base.toMutableList()
                if (mut.isNotEmpty() && plug.powerWatts > mut.last()) mut[mut.lastIndex] = plug.powerWatts
                mut
            }

            PlugRichCard(
                plug = plug,
                seriesColor = seriesColor,
                locked = locked,
                rebooting = rebooting,
                timerSec = remTimer,
                utilityRate = snap.utilityRatePerKwh,
                samples = plugSamples,
                expanded = expandedPlugId == plug.entityId,
                onToggleExpand = {
                    expandedPlugId = if (expandedPlugId == plug.entityId) null else plug.entityId
                },
                onToggle = { checked ->
                    if (locked) {
                        onStatusMessage("${plug.shortName} is Safety Locked — unlock first")
                    } else {
                        scope.launch {
                            onStatusMessage("${plug.shortName}: ${HomeAssistantClient.setSinglePlug(ctx, plug.entityId, checked)}")
                            if (!checked) plugTimers.remove(plug.entityId)
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    }
                },
                onToggleLock = {
                    val nowLocked = HomeAssistantClient.togglePlugLock(ctx, plug.entityId)
                    if (nowLocked) plugTimers.remove(plug.entityId)
                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                    onStatusMessage(if (nowLocked) "${plug.shortName} Safety Locked" else "${plug.shortName} unlocked")
                },
                onCycleTimer = {
                    if (locked) {
                        onStatusMessage("${plug.shortName} is Safety Locked")
                    } else {
                        val next = when {
                            remTimer <= 0 -> 15 * 60
                            remTimer <= 15 * 60 -> 30 * 60
                            remTimer <= 30 * 60 -> 60 * 60
                            remTimer <= 60 * 60 -> 120 * 60
                            else -> 0
                        }
                        if (next > 0) {
                            plugTimers[plug.entityId] = next
                            onStatusMessage("${plug.shortName} auto-off in ${next / 60}m")
                            if (!plug.isOn) {
                                scope.launch {
                                    HomeAssistantClient.setSinglePlug(ctx, plug.entityId, true)
                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                }
                            }
                        } else {
                            plugTimers.remove(plug.entityId)
                            onStatusMessage("${plug.shortName} timer cleared")
                        }
                    }
                },
                onReboot = {
                    if (!locked && !rebooting) {
                        scope.launch {
                            rebootingIds = rebootingIds + plug.entityId
                            plugTimers.remove(plug.entityId)
                            onStatusMessage("Power-cycling ${plug.shortName} (OFF 5s)…")
                            onStatusMessage(HomeAssistantClient.rebootPlug(ctx, plug.entityId, plug.shortName))
                            rebootingIds = rebootingIds - plug.entityId
                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    }
                },
                onSchedule = { schedulingPlugId = plug.entityId },
                onSnapUpdated = onSnapUpdated,
                onStatusMessage = onStatusMessage,
            )
        }
    }

    // All Smart Devices & HA Logbook Explorer
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("HA Fleet & Logbook", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        text = "${snap.totalEntitiesCount} entities · ${if (snap.updatesAvailable > 0) "${snap.updatesAvailable} update(s)" else "Up to date"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = showEntitiesExplorer,
                        onClick = { showEntitiesExplorer = !showEntitiesExplorer },
                        label = { Text("Entities") },
                    )
                    FilterChip(
                        selected = showLogbook,
                        onClick = {
                            showLogbook = !showLogbook
                            if (showLogbook && logbook.isEmpty()) {
                                loadingLogbook = true
                                scope.launch {
                                    logbook = HomeAssistantClient.fetchLogbook(ctx, hours = 24)
                                    loadingLogbook = false
                                }
                            }
                        },
                        leadingIcon = { Icon(Icons.Rounded.History, null, Modifier.size(15.dp)) },
                        label = { Text("Log") },
                    )
                }
            }

            AnimatedVisibility(visible = showEntitiesExplorer) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider()
                    snap.otherEntities.take(25).forEach { ent ->
                        val controllable = ent.domain in setOf("switch", "input_boolean", "scene", "script")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = controllable) {
                                    scope.launch {
                                        onStatusMessage(HomeAssistantClient.toggleGenericEntity(ctx, ent))
                                        onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                    }
                                }
                                .padding(vertical = 4.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ent.friendlyName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(ent.entityId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                text = if (ent.unit.isNotBlank()) "${ent.state} ${ent.unit}" else ent.state,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (ent.updateAvailable) Color(0xFFFFB84D) else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = showLogbook) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider()
                    if (loadingLogbook) {
                        Text("Loading 24h HA Logbook…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (logbook.isEmpty()) {
                        Text("No recent logbook entries.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        logbook.take(15).forEach { ev ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    text = "${ev.name} -> ${ev.state.ifBlank { ev.message }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = ev.whenIso.substringAfter("T").take(5),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (schedulingPlugId != null) {
        ScheduleEditorDialog(
            initial = null,
            snap = snap,
            defaultPlugEntityId = schedulingPlugId,
            onDismiss = { schedulingPlugId = null },
            onSave = { item ->
                scope.launch {
                    val (ok, msg) = HomeAssistantClient.saveSchedule(ctx, item)
                    onStatusMessage(msg)
                    if (ok) {
                        schedulingPlugId = null
                        onSchedulesReload()
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlugRichCard(
    plug: RoomPlugItem,
    seriesColor: Color,
    locked: Boolean,
    rebooting: Boolean,
    timerSec: Int,
    utilityRate: Double,
    samples: List<Double>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onToggleLock: () -> Unit,
    onCycleTimer: () -> Unit,
    onReboot: () -> Unit,
    onSchedule: () -> Unit,
    onSnapUpdated: (RoomLightsSnapshot) -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val inUse = plug.isAvailable && plug.isOn && (plug.deviceInUse || plug.powerWatts >= 1.5)
    var blueBri by remember(plug.entityId, plug.blueLedBrightness) { mutableFloatStateOf(plug.blueLedBrightness.coerceIn(1, 100).toFloat()) }
    var redBri by remember(plug.entityId, plug.redLedBrightness) { mutableFloatStateOf(plug.redLedBrightness.coerceIn(1, 100).toFloat()) }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(seriesColor))
                        Text(plug.shortName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        if (inUse) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF4CDF7A).copy(alpha = 0.20f),
                            ) {
                                Text(
                                    text = "IN USE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF4CDF7A),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = buildString {
                            append(String.format(Locale.US, "%.2f kWh · $%.2f", plug.dailyEnergyKwh, plug.dailyEnergyKwh * utilityRate))
                            if (plug.voltageVolts > 50.0) append(String.format(Locale.US, " · %.0fV", plug.voltageVolts))
                            if (plug.powerFactor > 0.01) append(String.format(Locale.US, " · PF %.2f", plug.powerFactor))
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                MiniBarHistogram(
                    samples = samples,
                    barColor = seriesColor,
                    modifier = Modifier
                        .width(66.dp)
                        .height(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                )

                Spacer(Modifier.width(8.dp))

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = when {
                            !plug.isAvailable -> "Offl"
                            rebooting -> "5s…"
                            !plug.isOn && plug.powerWatts < 0.1 -> "Off"
                            else -> HomeAssistantClient.formatWatts(plug.powerWatts)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = String.format(Locale.US, "%.2f A", plug.currentAmps),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.width(6.dp))

                Switch(
                    checked = plug.isOn,
                    enabled = plug.isAvailable && !rebooting,
                    onCheckedChange = onToggle,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                FilterChip(
                    selected = locked,
                    onClick = onToggleLock,
                    leadingIcon = { Icon(if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen, null, Modifier.size(14.dp)) },
                    label = { Text(if (locked) "Locked" else "Lock") },
                )
                FilterChip(
                    selected = timerSec > 0,
                    onClick = onCycleTimer,
                    leadingIcon = { Icon(Icons.Rounded.Timer, null, Modifier.size(14.dp)) },
                    label = { Text(if (timerSec > 0) formatCountdown(timerSec) else "Auto-Off") },
                )
                AssistChip(
                    enabled = !locked && !rebooting && plug.isAvailable,
                    onClick = onReboot,
                    leadingIcon = { Icon(Icons.Rounded.RestartAlt, null, Modifier.size(14.dp)) },
                    label = { Text("5s Reboot") },
                )
                AssistChip(
                    onClick = onSchedule,
                    leadingIcon = { Icon(Icons.Rounded.Schedule, null, Modifier.size(14.dp)) },
                    label = { Text("Schedule") },
                )
                FilterChip(
                    selected = expanded,
                    onClick = onToggleExpand,
                    leadingIcon = { Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.Tune, null, Modifier.size(14.dp)) },
                    label = { Text("Config") },
                )
            }

            // Expandable ESPHome Plug Hardware Config Drawer
            AnimatedVisibility(visible = expanded) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("ESPHome Plug Hardware Config", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)

                        if (!plug.bootStateEntityId.isNullOrBlank() && plug.bootStateOptions.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Power-Loss Boot State", style = MaterialTheme.typography.labelSmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    plug.bootStateOptions.forEach { opt ->
                                        FilterChip(
                                            selected = plug.bootState == opt,
                                            onClick = {
                                                scope.launch {
                                                    onStatusMessage(HomeAssistantClient.setSelectOption(ctx, plug.bootStateEntityId, opt))
                                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                                }
                                            },
                                            label = { Text(opt) },
                                        )
                                    }
                                }
                            }
                        }

                        if (!plug.buttonConfigEntityId.isNullOrBlank() && plug.buttonConfigOptions.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Physical Button Behavior", style = MaterialTheme.typography.labelSmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    plug.buttonConfigOptions.forEach { opt ->
                                        FilterChip(
                                            selected = plug.buttonConfig == opt,
                                            onClick = {
                                                scope.launch {
                                                    onStatusMessage(HomeAssistantClient.setSelectOption(ctx, plug.buttonConfigEntityId, opt))
                                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                                }
                                            },
                                            label = { Text(opt) },
                                        )
                                    }
                                }
                            }
                        }

                        if (!plug.blueLedConfigEntityId.isNullOrBlank() && plug.blueLedConfigOptions.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Blue Status LED Mode", style = MaterialTheme.typography.labelSmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    plug.blueLedConfigOptions.forEach { opt ->
                                        FilterChip(
                                            selected = plug.blueLedConfig == opt,
                                            onClick = {
                                                scope.launch {
                                                    onStatusMessage(HomeAssistantClient.setSelectOption(ctx, plug.blueLedConfigEntityId, opt))
                                                    onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                                }
                                            },
                                            label = { Text(opt) },
                                        )
                                    }
                                }
                            }
                        }

                        if (!plug.blueLedEntityId.isNullOrBlank()) {
                            Column {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Blue LED Brightness", style = MaterialTheme.typography.labelSmall)
                                    Text("${blueBri.roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Slider(
                                    value = blueBri,
                                    onValueChange = { blueBri = it },
                                    valueRange = 1f..100f,
                                    onValueChangeFinished = {
                                        scope.launch {
                                            onStatusMessage(HomeAssistantClient.setNumberValue(ctx, plug.blueLedEntityId, blueBri.roundToInt().toDouble()))
                                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                        }
                                    },
                                )
                            }
                        }

                        if (!plug.redLedEntityId.isNullOrBlank()) {
                            Column {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Red LED Brightness", style = MaterialTheme.typography.labelSmall)
                                    Text("${redBri.roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Slider(
                                    value = redBri,
                                    onValueChange = { redBri = it },
                                    valueRange = 1f..100f,
                                    onValueChangeFinished = {
                                        scope.launch {
                                            onStatusMessage(HomeAssistantClient.setNumberValue(ctx, plug.redLedEntityId, redBri.roundToInt().toDouble()))
                                            onSnapUpdated(HomeAssistantClient.readCached(ctx))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
