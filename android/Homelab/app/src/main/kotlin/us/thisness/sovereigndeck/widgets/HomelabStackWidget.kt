package us.thisness.sovereigndeck.widgets

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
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
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import us.thisness.sovereigndeck.MainActivity
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.HomelabApiClient
import us.thisness.sovereigndeck.data.HomelabStackSnapshot
import java.util.Locale

class HomelabStackWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val stack = HomelabApiClient.readCached(context)
        val lights = HomeAssistantClient.readCached(context)
        val openStackIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("tab", "stack")
        }
        provideContent {
            GlanceTheme {
                HomelabStackWidgetContent(
                    stack = stack,
                    totalWatts = lights.totalPowerWatts,
                    openStackIntent = openStackIntent,
                )
            }
        }
    }
}

@Composable
private fun HomelabStackWidgetContent(
    stack: HomelabStackSnapshot,
    totalWatts: Double,
    openStackIntent: Intent,
) {
    val wanStr = when {
        !stack.online -> "Sync…"
        stack.wan.online -> String.format(Locale.US, "%.0fms", stack.wan.isp.avgMs.coerceAtLeast(0.0))
        else -> "DOWN"
    }
    val zimaTemp = if (stack.pve.online) String.format(Locale.US, "%.0f°C", stack.pve.cpuTempC) else "--"
    val slateTemp = if (stack.slate.online) String.format(Locale.US, "%.0f°C", stack.slate.peakTempC) else "--"
    val aghStr = when {
        !stack.adguard.online -> "OFF"
        !stack.adguard.protectionEnabled -> "PAUSED"
        else -> String.format(Locale.US, "%.0f%%", stack.adguard.blockPct)
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(12.dp),
    ) {
        // Header Row (tap opens Stack tab)
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .clickable(actionStartActivity(openStackIntent)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Homelab Stack",
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(GlanceModifier.defaultWeight())
            Text(
                text = if (totalWatts > 0.5) String.format(Locale.US, "⚡ %.0fW · ", totalWatts) else "",
                style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold),
            )
            Text(
                text = "${stack.nodesOnline}/${stack.nodesTotal} UP",
                style = TextStyle(
                    color = if (stack.nodesOnline == stack.nodesTotal) GlanceTheme.colors.primary else GlanceTheme.colors.error,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }

        Spacer(GlanceModifier.height(8.dp))

        // Metrics Strip
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            StackMetricPill("WAN", wanStr, GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            StackMetricPill("Zima", zimaTemp, GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            StackMetricPill("Slate", slateTemp, GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            StackMetricPill("AdGuard", aghStr, GlanceModifier.defaultWeight())
        }

        Spacer(GlanceModifier.height(8.dp))

        // Quick Action Row
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            val aghPaused = stack.adguard.online && !stack.adguard.protectionEnabled
            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxSize()
                    .cornerRadius(14.dp)
                    .background(if (aghPaused) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer)
                    .clickable(
                        actionRunCallback<MeshActionCallback>(
                            actionParametersOf(PARAM_ACTION to if (aghPaused) "adguard_resume" else "adguard_pause_5m"),
                        ),
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (aghPaused) "Resume DNS" else "Pause DNS 5m",
                    style = TextStyle(
                        color = if (aghPaused) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
            Spacer(GlanceModifier.width(6.dp))
            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxSize()
                    .cornerRadius(14.dp)
                    .background(GlanceTheme.colors.surfaceVariant)
                    .clickable(
                        actionRunCallback<MeshActionCallback>(
                            actionParametersOf(PARAM_ACTION to "wol_legion"),
                        ),
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Wake Legion",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
            Spacer(GlanceModifier.width(6.dp))
            Box(
                modifier = GlanceModifier
                    .cornerRadius(14.dp)
                    .background(GlanceTheme.colors.surfaceVariant)
                    .clickable(
                        actionRunCallback<MeshActionCallback>(
                            actionParametersOf(PARAM_ACTION to "stack_refresh"),
                        ),
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "↻",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }
}

@Composable
private fun StackMetricPill(label: String, value: String, modifier: GlanceModifier) {
    Column(
        modifier = modifier
            .cornerRadius(12.dp)
            .background(GlanceTheme.colors.surfaceVariant)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 10.sp),
            maxLines = 1,
        )
        Text(
            text = value,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
    }
}

class HomelabStackWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HomelabStackWidget()
}
