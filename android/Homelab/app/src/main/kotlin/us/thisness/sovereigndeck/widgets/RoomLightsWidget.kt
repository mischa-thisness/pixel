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

class RoomLightsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val lights = HomeAssistantClient.readCached(context)
        provideContent {
            GlanceTheme {
                RoomLightsContent(context, lights)
            }
        }
    }
}

@Composable
private fun RoomLightsContent(context: Context, snap: RoomLightsSnapshot) {
    val openLightsIntent = Intent(context, LightsSheetActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra("tab", 0)
    }
    val openPlugsIntent = Intent(context, LightsSheetActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra("tab", 1)
    }

    val titleText = when {
        !snap.hasToken -> "Lights · Set Token"
        !snap.online && snap.totalCount == 0 -> "Lights · Offline"
        !snap.anyOn -> "Lights · All Off"
        snap.colorMode == "rgb" -> "Lights · ${snap.onCount}/${snap.totalCount} · ${snap.avgBrightnessPct}% · RGB"
        else -> "Lights · ${snap.onCount}/${snap.totalCount} · ${snap.avgBrightnessPct}% · ${snap.avgKelvin}K"
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(12.dp),
    ) {
        // Header — tap title for Lights/Color/Schedules, tap ⚡ pill for Plugs & Histogram
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier
                    .defaultWeight()
                    .clickable(actionStartActivity(openLightsIntent)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_lightbulb),
                    contentDescription = "Room Lights",
                    colorFilter = ColorFilter.tint(
                        if (snap.anyOn) GlanceTheme.colors.primary else GlanceTheme.colors.onSurfaceVariant,
                    ),
                    modifier = GlanceModifier.size(18.dp),
                )
                Spacer(GlanceModifier.width(6.dp))
                Text(
                    text = titleText,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
            if (snap.hasPlugs) {
                Spacer(GlanceModifier.width(5.dp))
                Box(
                    modifier = GlanceModifier
                        .cornerRadius(12.dp)
                        .background(GlanceTheme.colors.tertiaryContainer)
                        .clickable(actionStartActivity(openPlugsIntent))
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "⚡${HomeAssistantClient.formatWatts(snap.totalPowerWatts)}",
                        style = TextStyle(
                            color = GlanceTheme.colors.onTertiaryContainer,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                }
            }
            Spacer(GlanceModifier.width(5.dp))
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
                    contentDescription = "Refresh Lights",
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                    modifier = GlanceModifier.size(15.dp),
                )
            }
        }

        Spacer(GlanceModifier.height(8.dp))

        // Row 1: Off/On | Night | Cozy | Bright | Ember RGB
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = if (snap.anyOn) "Off" else "On",
                active = !snap.anyOn && snap.totalCount > 0,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_toggle_all")),
            )
            Spacer(GlanceModifier.width(4.dp))
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Night",
                active = snap.activePreset == "night" || snap.activePreset == "dim",
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_preset_night")),
            )
            Spacer(GlanceModifier.width(4.dp))
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Cozy",
                active = snap.activePreset == "cozy",
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_preset_cozy")),
            )
            Spacer(GlanceModifier.width(4.dp))
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Bright",
                active = snap.activePreset == "bright",
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_preset_bright")),
            )
            Spacer(GlanceModifier.width(4.dp))
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Ember",
                active = snap.activePreset == "ember" || snap.colorMode == "rgb",
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_preset_ember")),
            )
        }

        Spacer(GlanceModifier.height(6.dp))

        // Row 2: Per-Room Toggles — Overhead | Desk | Bath
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Overhead",
                active = snap.overheadOn,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_room_overhead")),
            )
            Spacer(GlanceModifier.width(6.dp))
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Desk",
                active = snap.deskOn,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_room_desk")),
            )
            Spacer(GlanceModifier.width(6.dp))
            LightPillButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Bath",
                active = snap.bathOn,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "lights_room_bath")),
            )
        }
    }
}

@Composable
private fun LightPillButton(
    modifier: GlanceModifier,
    label: String,
    active: Boolean,
    onClick: Action,
) {
    val bg = if (active) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer
    val fg = if (active) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer
    Box(
        modifier = modifier
            .cornerRadius(15.dp)
            .background(bg)
            .clickable(onClick)
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(color = fg, fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
    }
}

class RoomLightsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RoomLightsWidget()
}
