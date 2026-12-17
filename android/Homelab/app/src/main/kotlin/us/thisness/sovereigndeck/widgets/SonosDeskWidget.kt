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
import us.thisness.sovereigndeck.MainActivity
import us.thisness.sovereigndeck.R
import us.thisness.sovereigndeck.data.DeckSnapshot
import us.thisness.sovereigndeck.data.MeshStateStore

class SonosDeskWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = MeshStateStore.read(context)
        val openDevices = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("tab", "devices")
        }
        provideContent {
            GlanceTheme {
                SonosDeskContent(snap, actionStartActivity(openDevices))
            }
        }
    }
}

@Composable
private fun SonosDeskContent(snap: DeckSnapshot, openDevicesAction: Action) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(12.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier.defaultWeight().clickable(openDevicesAction),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_sonos),
                    contentDescription = "Sonos Beam",
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    modifier = GlanceModifier.size(18.dp),
                )
                Spacer(GlanceModifier.width(6.dp))
                Text(
                    text = if (snap.sonosMuted) "Beam · Muted (${snap.sonosVolume}%)" else "Sonos Beam · ${snap.sonosVolume}%",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 13.sp,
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
                    .clickable(actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "refresh"))),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_refresh),
                    contentDescription = "Refresh",
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                    modifier = GlanceModifier.size(15.dp),
                )
            }
        }

        Spacer(GlanceModifier.height(8.dp))

        // Row 1: Vol -5 | Mute | Vol +5
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            SonosButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Vol −",
                active = false,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "sonos_vol_down")),
            )
            Spacer(GlanceModifier.width(6.dp))
            SonosButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = if (snap.sonosMuted) "Muted" else "Mute",
                active = snap.sonosMuted,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "sonos_mute")),
            )
            Spacer(GlanceModifier.width(6.dp))
            SonosButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Vol +",
                active = false,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "sonos_vol_up")),
            )
        }

        Spacer(GlanceModifier.height(6.dp))

        // Row 2: Night Sound | Speech | AirPods -> Mac
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            SonosButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Night",
                active = snap.sonosNightMode,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "sonos_night")),
            )
            Spacer(GlanceModifier.width(6.dp))
            SonosButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Speech",
                active = snap.sonosSpeechMode,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "sonos_speech")),
            )
            Spacer(GlanceModifier.width(6.dp))
            SonosButton(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                label = "Pods→Mac",
                active = false,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "airpods_mac")),
            )
        }
    }
}

@Composable
private fun SonosButton(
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
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
    }
}

class SonosDeskWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SonosDeskWidget()
}
