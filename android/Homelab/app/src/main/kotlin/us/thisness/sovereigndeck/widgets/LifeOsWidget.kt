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
import us.thisness.sovereigndeck.AntigravityAgentActivity
import us.thisness.sovereigndeck.AntigravityVoiceActivity
import us.thisness.sovereigndeck.data.LifeOsSummarySnapshot
import us.thisness.sovereigndeck.data.SovereignClient

/**
 * Widget #9: Life & Cortex Standing-Intent Material You Glance Widget (4x2).
 * Backed by your always-on homelab host (/v1/mobile/life-summary) with 1-tap Voice & Refresh.
 */
class LifeOsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val life = SovereignClient.readCachedLifeSummary(context)
        val openAgentIntent = Intent(context, AntigravityAgentActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("peer", "homelab-host")
        }
        val voiceIntent = Intent(context, AntigravityVoiceActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("peer", "homelab-host")
        }
        provideContent {
            GlanceTheme {
                LifeOsWidgetContent(
                    life = life,
                    openAgentIntent = openAgentIntent,
                    voiceIntent = voiceIntent,
                )
            }
        }
    }
}

@Composable
private fun LifeOsWidgetContent(
    life: LifeOsSummarySnapshot,
    openAgentIntent: Intent,
    voiceIntent: Intent,
) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(12.dp),
    ) {
        // Header Row
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .clickable(actionStartActivity(openAgentIntent)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Life · Cortex",
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(GlanceModifier.defaultWeight())
            if (life.loaded) {
                if (life.p0Count > 0) {
                    Text(
                        text = "${life.p0Count} P0 · ",
                        style = TextStyle(
                            color = GlanceTheme.colors.error,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
                Text(
                    text = "${life.openCount} Open",
                    style = TextStyle(
                        color = GlanceTheme.colors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            } else {
                Text(
                    text = "Tap ↻ Sync",
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
                )
            }
        }

        Spacer(GlanceModifier.height(6.dp))

        // Top 3 Action Items
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight()
                .clickable(actionStartActivity(openAgentIntent)),
        ) {
            if (life.topItems.isEmpty()) {
                Text(
                    text = if (life.loaded) "All clear — zero open items." else "Syncing with homelab host…",
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
                    maxLines = 2,
                )
            } else {
                life.topItems.take(3).forEach { item ->
                    Row(
                        modifier = GlanceModifier.fillMaxWidth().padding(vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.priority,
                            style = TextStyle(
                                color = if (item.priority == "P0") GlanceTheme.colors.error else GlanceTheme.colors.primary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        Spacer(GlanceModifier.width(5.dp))
                        Text(
                            text = item.title,
                            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 11.sp),
                            maxLines = 1,
                            modifier = GlanceModifier.defaultWeight(),
                        )
                        if (item.dueDate.isNotBlank()) {
                            Spacer(GlanceModifier.width(4.dp))
                            Text(
                                text = item.dueDate.removePrefix("2026-").removePrefix("2027-"),
                                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 10.sp),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        Spacer(GlanceModifier.height(6.dp))

        // Bottom Bar: Standing Intent + Voice + Refresh
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val intentPreview = life.standingIntents.firstOrNull()?.title
                ?: life.nextEventTitle.ifBlank { "${life.overdueCount} due · host live" }
            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.surfaceVariant)
                    .clickable(actionStartActivity(openAgentIntent))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "Dot: $intentPreview",
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 10.sp),
                    maxLines = 1,
                )
            }
            Spacer(GlanceModifier.width(6.dp))
            Box(
                modifier = GlanceModifier
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.primaryContainer)
                    .clickable(actionStartActivity(voiceIntent))
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Voice",
                    style = TextStyle(
                        color = GlanceTheme.colors.onPrimaryContainer,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            Spacer(GlanceModifier.width(5.dp))
            Box(
                modifier = GlanceModifier
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.surfaceVariant)
                    .clickable(
                        actionRunCallback<MeshActionCallback>(
                            actionParametersOf(PARAM_ACTION to "life_refresh"),
                        ),
                    )
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "↻",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }
}

class LifeOsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = LifeOsWidget()
}
