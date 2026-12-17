package us.thisness.sovereigndeck.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.glance.unit.ColorProvider
import us.thisness.sovereigndeck.MainActivity
import us.thisness.sovereigndeck.QuickAskActivity
import us.thisness.sovereigndeck.R
import us.thisness.sovereigndeck.data.DeckSnapshot
import us.thisness.sovereigndeck.data.MeshStateStore
import us.thisness.sovereigndeck.data.SovereignClient

class RemoteDeckWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = MeshStateStore.read(context)
        val token = MeshStateStore.getToken(context)

        val bcBase = SovereignClient.bookcastUrl(context)
        val bookcastUrl = if (bcBase.isNotEmpty() && token.isNotEmpty()) "$bcBase/#token=$token" else bcBase
        val bookcastIntent = if (bookcastUrl.isNotEmpty()) {
            Intent(Intent.ACTION_VIEW, Uri.parse(bookcastUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("tab", "devices")
            }
        }
        val apolloUrl = SovereignClient.apolloUrl(context)
        val artemisIntent = (
            context.packageManager.getLaunchIntentForPackage("com.limelight.noir")
                ?: context.packageManager.getLaunchIntentForPackage("com.limelight")
                ?: if (apolloUrl.isNotEmpty()) Intent(Intent.ACTION_VIEW, Uri.parse(apolloUrl))
                else Intent(context, MainActivity::class.java).putExtra("tab", "devices")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        val askIntent = Intent(context, QuickAskActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("peer", "workstation-mac")
        }
        val openDevicesIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("tab", "devices")
        }

        provideContent {
            GlanceTheme {
                RemoteDeckContent(
                    snap = snap,
                    bookcastAction = actionStartActivity(bookcastIntent),
                    artemisAction = actionStartActivity(artemisIntent),
                    askAction = actionStartActivity(askIntent),
                    openDevicesAction = actionStartActivity(openDevicesIntent),
                )
            }
        }
    }
}

@Composable
private fun RemoteDeckContent(
    snap: DeckSnapshot,
    bookcastAction: Action,
    artemisAction: Action,
    askAction: Action,
    openDevicesAction: Action,
) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(12.dp),
    ) {
        // Header: live node status badges (tap -> Devices tab) + tap-to-refresh
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier.defaultWeight().clickable(openDevicesAction),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusChip(
                    label = if (snap.mbookOnline) "● Mac" else "○ Mac",
                    online = snap.mbookOnline,
                )
                Spacer(GlanceModifier.width(5.dp))
                StatusChip(
                    label = if (snap.legionOnline) "● Win" else "○ Win",
                    online = snap.legionOnline,
                )
                Spacer(GlanceModifier.width(5.dp))
                StatusChip(
                    label = if (snap.zimaOnline) "● Zima" else "○ Zima",
                    online = snap.zimaOnline,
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
                    modifier = GlanceModifier.size(16.dp),
                )
            }
        }

        Spacer(GlanceModifier.height(8.dp))

        // Row 1: BookCast | Artemis | Virtual 20:9
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            DeckTile(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_bookcast,
                label = "BookCast",
                active = snap.bookcastOk,
                onClick = bookcastAction,
            )
            Spacer(GlanceModifier.width(6.dp))
            DeckTile(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_artemis,
                label = "Artemis",
                active = snap.legionOnline,
                onClick = artemisAction,
            )
            Spacer(GlanceModifier.width(6.dp))
            DeckTile(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_virtual_display,
                label = if (snap.virtualDisplayActive) "Virt ON" else "Virt 20:9",
                active = snap.virtualDisplayActive,
                highlightPrimary = snap.virtualDisplayActive,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "virtual_toggle")),
            )
        }

        Spacer(GlanceModifier.height(6.dp))

        // Row 2: Phone/Desk Res | Wake Mac | Ask AGY
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            val isPhone = snap.activePreset == "phone"
            DeckTile(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_phone_res,
                label = if (isPhone) "Phone Res" else "Desk Res",
                active = isPhone,
                highlightPrimary = isPhone,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "preset_toggle")),
            )
            Spacer(GlanceModifier.width(6.dp))
            DeckTile(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_wake,
                label = "Wake Mac",
                active = false,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "wake_mac")),
            )
            Spacer(GlanceModifier.width(6.dp))
            DeckTile(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_ask,
                label = "Ask AI",
                active = true,
                onClick = askAction,
            )
        }
    }
}

@Composable
private fun StatusChip(label: String, online: Boolean) {
    Box(
        modifier = GlanceModifier
            .cornerRadius(12.dp)
            .background(if (online) GlanceTheme.colors.primaryContainer else GlanceTheme.colors.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = if (online) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSurfaceVariant,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun DeckTile(
    modifier: GlanceModifier,
    iconRes: Int,
    label: String,
    active: Boolean,
    highlightPrimary: Boolean = false,
    onClick: Action,
) {
    val bg: ColorProvider = when {
        highlightPrimary -> GlanceTheme.colors.primary
        active -> GlanceTheme.colors.secondaryContainer
        else -> GlanceTheme.colors.surfaceVariant
    }
    val fg: ColorProvider = when {
        highlightPrimary -> GlanceTheme.colors.onPrimary
        active -> GlanceTheme.colors.onSecondaryContainer
        else -> GlanceTheme.colors.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .cornerRadius(16.dp)
            .background(bg)
            .clickable(onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = label,
            colorFilter = ColorFilter.tint(fg),
            modifier = GlanceModifier.size(20.dp),
        )
        Spacer(GlanceModifier.height(3.dp))
        Text(
            text = label,
            style = TextStyle(color = fg, fontSize = 11.sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
    }
}

class RemoteDeckWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RemoteDeckWidget()
}
