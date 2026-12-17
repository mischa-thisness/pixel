package us.thisness.sovereigndeck.voice;

import android.net.Uri;
import android.telecom.Call;
import android.telecom.CallScreeningService;
import android.util.Log;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import us.thisness.sovereigndeck.data.MeshStateStore;
import us.thisness.sovereigndeck.telemetry.TelemetryCollector;
import us.thisness.sovereigndeck.telemetry.TelemetryRingDb;

/**
 * Phase 2 Android CallScreeningService (ROLE_CALL_SCREENING) for SovereignDeck v3.7.0.
 *
 * Evaluates inbound calls pre-ring (<5s SLA) against local TelemetryRingDb screening_rules
 * and an optional fast (500ms timeout) provisioned voice-bridge lookup:
 *  - allow:   Normal Google Dialer ring (Pixel Call Notes preserved!)
 *  - silence: Silences ring so T-Mobile **61* Conditional Call Forwarding routes to AI Receptionist
 *  - reject:  Rejects so T-Mobile **67* CFB routes immediately to AI Receptionist
 *
 * Safety: Never blocks emergency calls or short emergency numbers.
 */
public final class SovereignCallScreeningService extends CallScreeningService {
    private static final String TAG = "HomelabCallScreen";

    @Override
    public void onScreenCall(Call.Details callDetails) {
        if (callDetails == null) {
            respondToCall(callDetails, new CallResponse.Builder().build());
            return;
        }
        Uri handle = callDetails.getHandle();
        String rawNumber = (handle != null && handle.getSchemeSpecificPart() != null)
                ? handle.getSchemeSpecificPart().trim()
                : "";

        // Never touch emergency numbers
        if ("911".equals(rawNumber) || "112".equals(rawNumber) || "988".equals(rawNumber)) {
            respondToCall(callDetails, new CallResponse.Builder().build());
            return;
        }

        TelemetryRingDb db = TelemetryRingDb.get(this);
        String action = db.matchScreeningRule(rawNumber);
        String source = "local_rule";

        if (action == null) {
            String remoteAct = queryZimaPolicyFast(rawNumber, callDetails.getCallerDisplayName());
            if (remoteAct != null) {
                action = remoteAct;
                source = "zima_voice_bridge";
            }
        }
        if (action == null) {
            action = "allow";
            source = "default_allow";
        }

        CallResponse.Builder resp = new CallResponse.Builder();
        if ("silence".equals(action)) {
            resp.setDisallowCall(false).setSilenceCall(true);
        } else if ("reject".equals(action)) {
            resp.setDisallowCall(true).setRejectCall(true);
        } else {
            resp.setDisallowCall(false);
        }

        Log.i(TAG, "Screened " + TelemetryCollector.maskPhone(rawNumber) + " -> " + action + " (" + source + ")");
        db.insertCallEvent(
                UUID.randomUUID().toString(),
                "SCREENED_" + action.toUpperCase(),
                "CALL_SCREENING",
                TelemetryCollector.maskPhone(rawNumber),
                TelemetryCollector.sha256Short(rawNumber),
                callDetails.getCallerDisplayName() != null ? callDetails.getCallerDisplayName() : "",
                0, "", 0, "NONE", "NONE",
                "policy=" + action + " source=" + source
        );

        respondToCall(callDetails, resp.build());
    }

    private String queryZimaPolicyFast(String rawNumber, String displayName) {
        try {
            String token = MeshStateStore.INSTANCE.getToken(this);
            String evalUrl = MeshStateStore.getVoiceBridgeUrl(this);
            if (token == null || token.trim().isEmpty() || evalUrl == null || evalUrl.isEmpty()) return null;
            HttpURLConnection conn = (HttpURLConnection) new URL(evalUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(450);
            conn.setReadTimeout(650);
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + token.trim());
            conn.setRequestProperty("Content-Type", "application/json");
            JSONObject req = new JSONObject();
            req.put("number_masked", TelemetryCollector.maskPhone(rawNumber));
            req.put("number_hash", TelemetryCollector.sha256Short(rawNumber));
            req.put("display_name", displayName != null ? displayName : "");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(req.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() == 200) {
                InputStream is = conn.getInputStream();
                byte[] buf = new byte[1024];
                int n = is.read(buf);
                conn.disconnect();
                if (n > 0) {
                    JSONObject o = new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
                    String act = o.optString("action", "");
                    if ("allow".equals(act) || "silence".equals(act) || "reject".equals(act)) return act;
                }
            } else {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
            // Fast fail-open: never delay ring if voice-bridge is unreachable
        }
        return null;
    }
}
