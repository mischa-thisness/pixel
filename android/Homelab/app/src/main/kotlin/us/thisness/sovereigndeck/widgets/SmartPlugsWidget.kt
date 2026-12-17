package us.thisness.sovereigndeck.widgets

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import us.thisness.sovereigndeck.LightsSheetActivity
import us.thisness.sovereigndeck.R
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.RoomLightsSnapshot
import java.util.Locale

class SmartPlugsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = HomeAssistantClient.readCached(context)
        provideContent {
            GlanceTheme {
                SmartPlugsWidgetContent(context, snap)
            }
        }
    }
}

@Composable
private fun SmartPlugsWidgetContent(context: Context, snap: RoomLightsSnapshot) {
    val openPlugsIntent = Intent(context, LightsSheetActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra("tab", 1)
    }

    val headerTitle = when {
        !snap.hasToken -> "Plugs · Set HA Token"
        !snap.online && snap.plugs.isEmpty() -> "Plugs · Offline"
        else -> String.format(
            Locale.US,
            "%s · %.2f kWh ($%.2f)",
            HomeAssistantClient.formatWatts(snap.totalPowerWatts),
            snap.totalDailyEnergyKwh,
            snap.dailyCostUsd,
        )
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(12.dp),
    ) {
        // Header: live Watts + daily kWh/$ -> tap opens Plugs & Histogram
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier
                    .defaultWeight()
                    .clickable(actionStartActivity(openPlugsIntent)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_bolt),
                    contentDescription = "Smart Plugs",
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    modifier = GlanceModifier.size(18.dp),
                )
                Spacer(GlanceModifier.width(6.dp))
                Text(
                    text = headerTitle,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
            Spacer(GlanceModifier.width(6.dp))
            Box(
                modifier = GlanceModifier
                    .size(28.dp)
                    .cornerRadius(14.dp)
                    .background(GlanceTheme.colors.secondaryContainer)
                    .clickable(actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_refresh"))),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_refresh),
                    contentDescription = "Refresh Plugs",
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                    modifier = GlanceModifier.size(15.dp),
                )
            }
        }

        Spacer(GlanceModifier.height(8.dp))

        // Row 1: Auto-discovered Smart Plugs with live Watts & Lock indicator
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            val plugs = snap.plugs.take(4)
            if (plugs.isEmpty()) {
                PlugWidgetTile(
                    modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                    title = "Tap to Sync",
                    subtitle = "Smart Plugs",
                    active = false,
                    onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_refresh")),
                )
            } else {
                plugs.forEachIndexed { idx, plug ->
                    if (idx > 0) Spacer(GlanceModifier.width(5.dp))
                    val locked = snap.isLocked(plug.entityId)
                    val prefix = if (locked) "🔒 " else ""
                    val wLabel = if (!plug.isAvailable) "Offl" else if (!plug.isOn) "Off" else HomeAssistantClient.formatWatts(plug.powerWatts)
                    PlugWidgetTile(
                        modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                        title = "$prefix${plug.shortName}",
                        subtitle = wLabel,
                        active = plug.isOn,
                        onClick = actionRunCallback<MeshActionCallback>(
                            actionParametersOf(
                                PARAM_ACTION to "plug_toggle",
                                PARAM_ENTITY_ID to plug.entityId,
                            ),
                        ),
                    )
                }
            }
        }

        Spacer(GlanceModifier.height(6.dp))

        // Row 2: Vampire Off | Plug LEDs | Histogram
        Row(modifier = GlanceModifier.fillMaxWidth().height(34.dp)) {
            PlugActionPill(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "⚡ Vampire",
                active = false,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "plugs_vampire_off")),
            )
            Spacer(GlanceModifier.width(6.dp))
            PlugActionPill(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = if (snap.plugLedsDimmed) "LEDs: Off" else "LEDs: On",
                active = snap.plugLedsDimmed,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "plugs_toggle_leds")),
            )
            Spacer(GlanceModifier.width(6.dp))
            PlugActionPill(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Histogram",
                active = true,
                onClick = actionStartActivity(openPlugsIntent),
            )
        }
    }
}

@Composable
private fun PlugWidgetTile(
    modifier: GlanceModifier,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: Action,
) {
    val bg = if (active) GlanceTheme.colors.primaryContainer else GlanceTheme.colors.surfaceVariant
    val fg = if (active) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSurfaceVariant
    Column(
        modifier = modifier
            .cornerRadius(15.dp)
            .background(bg)
            .clickable(onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = TextStyle(color = fg, fontSize = 11.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        Text(
            text = subtitle,
            style = TextStyle(color = fg, fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
    }
}

@Composable
private fun PlugActionPill(
    modifier: GlanceModifier,
    label: String,
    active: Boolean,
    onClick: Action,
) {
    val bg = if (active) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer
    val fg = if (active) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer
    Box(
        modifier = modifier
            .cornerRadius(14.dp)
            .background(bg)
            .clickable(onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(color = fg, fontSize = 11.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
    }
}

class SmartPlugsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SmartPlugsWidget()
}
