package us.thisness.sovereigndeck.widgets

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
import us.thisness.sovereigndeck.beacon.SleepToggleWidgetProvider
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.HomelabApiClient
import us.thisness.sovereigndeck.data.SovereignClient

val PARAM_ACTION = ActionParameters.Key<String>("action")
val PARAM_ENTITY_ID = ActionParameters.Key<String>("entity_id")

object WidgetRefresher {
    suspend fun updateAllWidgets(context: Context) {
        runCatching { RemoteDeckWidget().updateAll(context) }
        runCatching { QuickAskWidget().updateAll(context) }
        runCatching { SonosDeskWidget().updateAll(context) }
        runCatching { MeshMonitorWidget().updateAll(context) }
        runCatching { RoomLightsWidget().updateAll(context) }
        runCatching { SmartPlugsWidget().updateAll(context) }
        runCatching { HomelabStackWidget().updateAll(context) }
        runCatching { LifeOsWidget().updateAll(context) }
        runCatching { SleepToggleWidgetProvider.updateAllWidgets(context) }
    }

    fun showToast(context: Context, message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }
}

class MeshActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val action = parameters[PARAM_ACTION] ?: "refresh"
        val entityId = parameters[PARAM_ENTITY_ID] ?: ""
        val msg = when (action) {
            "refresh" -> {
                SovereignClient.refreshAll(context)
                "Homelab synced"
            }
            "kill_active" -> SovereignClient.cancelActiveJob(context)
            "displays_off" -> SovereignClient.triggerDisplaysOff(context)
            "displays_wake" -> SovereignClient.triggerDisplaysWake(context)
            "virtual_toggle" -> SovereignClient.toggleVirtualDisplay(context, "toggle")
            "preset_toggle" -> SovereignClient.toggleDisplayPreset(context)
            "wake_mac" -> SovereignClient.wakeMac(context)
            "sonos_vol_down" -> SovereignClient.adjustSonosVolume(context, -5)
            "sonos_vol_up" -> SovereignClient.adjustSonosVolume(context, +5)
            "sonos_mute" -> SovereignClient.toggleSonosMute(context)
            "sonos_night" -> SovereignClient.toggleSonosEq(context, "NightMode")
            "sonos_speech" -> SovereignClient.toggleSonosEq(context, "DialogLevel")
            "airpods_mac" -> SovereignClient.handoffAudioToMac(context)
            "lights_refresh" -> {
                HomeAssistantClient.refreshLights(context)
                "Smart Home synced"
            }
            "lights_toggle_all" -> HomeAssistantClient.toggleAll(context)
            "lights_preset_night" -> HomeAssistantClient.applyPreset(context, "night")
            "lights_preset_dim" -> HomeAssistantClient.applyPreset(context, "dim")
            "lights_preset_cozy" -> HomeAssistantClient.applyPreset(context, "cozy")
            "lights_preset_bright" -> HomeAssistantClient.applyPreset(context, "bright")
            "lights_preset_daylight" -> HomeAssistantClient.applyPreset(context, "daylight")
            "lights_preset_ember" -> HomeAssistantClient.applyPreset(context, "ember")
            "lights_room_overhead" -> HomeAssistantClient.toggleRoom(context, "overhead")
            "lights_room_desk" -> HomeAssistantClient.toggleRoom(context, "desk")
            "lights_room_bath" -> HomeAssistantClient.toggleRoom(context, "bath")
            "plug_toggle" -> {
                if (entityId.isNotBlank()) HomeAssistantClient.toggleSinglePlug(context, entityId)
                else "No plug specified"
            }
            "plugs_vampire_off" -> HomeAssistantClient.vampireOffPlugs(context, idleThresholdWatts = 5.0)
            "plugs_toggle_leds" -> {
                val cur = HomeAssistantClient.readCached(context)
                HomeAssistantClient.setPlugLedsMode(context, if (cur.plugLedsDimmed) "on" else "off")
            }
            "stack_refresh" -> {
                HomelabApiClient.fetchStatus(context, force = true)
                "Homelab Stack synced"
            }
            "adguard_pause_5m" -> {
                val (_, m) = HomelabApiClient.setAdGuardProtection(context, enabled = false, durationMinutes = 5)
                HomelabApiClient.fetchStatus(context, force = true)
                m
            }
            "adguard_resume" -> {
                val (_, m) = HomelabApiClient.setAdGuardProtection(context, enabled = true)
                HomelabApiClient.fetchStatus(context, force = true)
                m
            }
            "wol_legion" -> HomelabApiClient.sendWakeOnLan(context, "workstation-win").second
            "wol_mbook" -> HomelabApiClient.sendWakeOnLan(context, "workstation-mac").second
            "life_refresh" -> {
                val s = SovereignClient.refreshLifeSummary(context)
                if (s.loaded) "Life synced (${s.openCount} open)" else "Homelab host offline"
            }
            else -> {
                SovereignClient.refreshAll(context)
                "Updated"
            }
        }
        WidgetRefresher.updateAllWidgets(context)
        if (action != "refresh" && action != "lights_refresh") {
            WidgetRefresher.showToast(context, msg)
        }
    }
}
