package us.thisness.sovereigndeck.beacon;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import us.thisness.sovereigndeck.data.HomeAssistantClient;
import us.thisness.sovereigndeck.data.HomelabApiClient;
import us.thisness.sovereigndeck.data.MeshStateStore;
import us.thisness.sovereigndeck.data.SonosUpnpClient;

/**
 * Non-exported receiver (reachable only by ADB shell/root and the Homelab app itself)
 * supporting deterministic provisioning and config reload via `adb shell am broadcast`.
 */
public class ProvisionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String secretHex = intent.getStringExtra(DeskBeaconService.EXTRA_SECRET_HEX);
        String bridgeToken = intent.getStringExtra(DeskBeaconService.EXTRA_BRIDGE_TOKEN);
        String haToken = intent.getStringExtra("ha_token");
        String haUrl = intent.getStringExtra("ha_url");
        String meshToken = intent.getStringExtra("mesh_token");
        String sonosIp = intent.getStringExtra("sonos_ip");
        String homelabUrl = intent.getStringExtra("homelab_api_url");
        String homelabToken = intent.getStringExtra("homelab_api_token");
        if (secretHex != null && !secretHex.trim().isEmpty()) {
            DeskBeaconService.provisionSecret(context, secretHex);
        }
        if (bridgeToken != null && !bridgeToken.trim().isEmpty()) {
            DeskBeaconService.provisionBridgeToken(context, bridgeToken);
        }
        if ((haToken != null && !haToken.trim().isEmpty()) || (haUrl != null && !haUrl.trim().isEmpty())) {
            HomeAssistantClient.saveConfig(context, haUrl, haToken);
        }
        if (meshToken != null && !meshToken.trim().isEmpty()) {
            MeshStateStore.saveToken(context, meshToken);
        }
        if (sonosIp != null && !sonosIp.trim().isEmpty()) {
            SonosUpnpClient.saveConfiguredIp(context, sonosIp);
        }
        if ((homelabUrl != null && !homelabUrl.trim().isEmpty()) || (homelabToken != null && !homelabToken.trim().isEmpty())) {
            HomelabApiClient.saveConfig(context, homelabUrl, homelabToken);
        }
        MeshStateStore.saveEndpoints(
                context,
                intent.getStringExtra("self_peer_name"),
                intent.getStringExtra("mac_peer_name"),
                intent.getStringExtra("win_peer_name"),
                intent.getStringExtra("server_peer_name"),
                intent.getStringExtra("owner_name"),
                intent.getStringExtra("mac_mesh_url"),
                intent.getStringExtra("win_mesh_url"),
                intent.getStringExtra("server_mesh_url"),
                intent.getStringExtra("bookcast_url"),
                intent.getStringExtra("apollo_url"),
                intent.getStringExtra("voice_bridge_url"),
                intent.getStringExtra("messages_mcp_url"),
                intent.getStringExtra("messages_ingest_urls")
        );
        Intent svc = new Intent(context, DeskBeaconService.class);
        svc.setAction(DeskBeaconService.ACTION_RELOAD_CONFIG);
        try {
            context.startForegroundService(svc);
        } catch (Exception ignored) {
        }
    }
}
