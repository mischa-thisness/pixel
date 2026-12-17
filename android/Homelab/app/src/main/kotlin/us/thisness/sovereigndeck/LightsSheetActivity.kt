package us.thisness.sovereigndeck

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.data.HaScheduleItem
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.PowerHistoryResult
import us.thisness.sovereigndeck.ui.LightsModuleContent
import us.thisness.sovereigndeck.ui.PlugsModuleContent
import us.thisness.sovereigndeck.widgets.WidgetRefresher

class LightsSheetActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialTab = intent?.getIntExtra("tab", 0) ?: 0
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = scheme) {
                LightsSheetScreen(initialTab = initialTab, onDismiss = { finish() })
            }
        }
    }
}

@Composable
private fun LightsSheetScreen(initialTab: Int, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var snap by remember { mutableStateOf(HomeAssistantClient.readCached(ctx)) }
    var selectedTab by remember { mutableIntStateOf(if (initialTab == 1) 1 else 0) }
    var schedules by remember { mutableStateOf<List<HaScheduleItem>>(emptyList()) }
    var historyHours by remember { mutableIntStateOf(24) }
    var history by remember { mutableStateOf(PowerHistoryResult(emptyMap(), List(24) { 0.0 }, 0.0)) }
    var historyLoading by remember { mutableStateOf(false) }

    fun loadHistory(hours: Int, idsOverride: List<String>? = null) {
        val ids = idsOverride ?: snap.plugs.mapNotNull { it.powerSensorEntityId }
        if (ids.isEmpty()) return
        historyLoading = true
        val buckets = when (hours) {
            6 -> 12
            48 -> 24
            168 -> 28
            else -> 24
        }
        scope.launch {
            history = HomeAssistantClient.fetchPowerHistory(ctx, ids, hours = hours, bucketCount = buckets)
            historyLoading = false
        }
    }

    fun reload() {
        scope.launch {
            val fresh = HomeAssistantClient.refreshLights(ctx)
            snap = fresh
            schedules = HomeAssistantClient.fetchSchedules(ctx)
            WidgetRefresher.updateAllWidgets(ctx)
            val ids = fresh.plugs.mapNotNull { it.powerSensorEntityId }
            if (ids.isNotEmpty()) loadHistory(historyHours, ids)
        }
    }

    LaunchedEffect(Unit) { reload() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(horizontal = 12.dp, vertical = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 8.dp,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            Column(
                modifier = Modifier
                    .padding(14.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (selectedTab == 0) Icons.Rounded.Lightbulb else Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Homelab · Smart Home",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            val i = Intent(ctx, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                putExtra("tab", if (selectedTab == 1) "plugs" else "lights")
                            }
                            ctx.startActivity(i)
                            onDismiss()
                        },
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open Full App")
                    }
                    IconButton(onClick = { reload() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }

                // Segmented Switcher: Lights | Plugs & Histogram
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val lightsLabel = if (snap.totalCount > 0) "Lights (${snap.onCount}/${snap.totalCount})" else "Lights"
                        val plugsLabel = if (snap.plugsTotalCount > 0) "Plugs (${snap.plugsOnCount}/${snap.plugsTotalCount})" else "Plugs"
                        SheetTabPill(lightsLabel, selectedTab == 0, { selectedTab = 0 }, Modifier.weight(1f))
                        SheetTabPill(plugsLabel, selectedTab == 1, { selectedTab = 1 }, Modifier.weight(1f))
                    }
                }

                if (selectedTab == 0) {
                    LightsModuleContent(
                        snap = snap,
                        schedules = schedules,
                        onSnapUpdated = { snap = it },
                        onSchedulesReload = { scope.launch { schedules = HomeAssistantClient.fetchSchedules(ctx) } },
                        onStatusMessage = { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() },
                        onJumpToPlugs = { selectedTab = 1 },
                    )
                } else {
                    PlugsModuleContent(
                        snap = snap,
                        history = history,
                        historyHours = historyHours,
                        historyLoading = historyLoading,
                        onSelectHistoryHours = { h ->
                            historyHours = h
                            loadHistory(h)
                        },
                        onSnapUpdated = { snap = it },
                        onSchedulesReload = { scope.launch { schedules = HomeAssistantClient.fetchSchedules(ctx) } },
                        onStatusMessage = { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() },
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
