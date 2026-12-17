package us.thisness.sovereigndeck.voice;

import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.util.Log;

/**
 * Phase 2 SelfManaged ConnectionService for SovereignDeck AI Voice Bridge barge-in / warm-transfer.
 *
 * Registers a CAPABILITY_SELF_MANAGED PhoneAccount so WebRTC/SIP voice sessions bridged from
 * homelab host integrate cleanly with Android 17 audio focus, Bluetooth HFP/LE Audio, and car audio
 * without replacing Google Dialer (preserving Pixel Call Notes).
 */
public final class SovereignVoiceConnectionService extends ConnectionService {
    private static final String TAG = "SovereignVoiceCS";
    public static final String ACCOUNT_ID = "sovereigndeck_voice_bridge";

    public static void ensurePhoneAccountRegistered(Context ctx) {
        try {
            TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
            if (tm == null) return;
            PhoneAccountHandle handle = new PhoneAccountHandle(
                    new ComponentName(ctx, SovereignVoiceConnectionService.class), ACCOUNT_ID);
            Bundle extras = new Bundle();
            extras.putBoolean(PhoneAccount.EXTRA_ADD_SELF_MANAGED_CALLS_TO_INCALLSERVICE, true);
            PhoneAccount account = PhoneAccount.builder(handle, "Sovereign AI Voice")
                    .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                    .setExtras(extras)
                    .build();
            tm.registerPhoneAccount(account);
            Log.i(TAG, "Registered SelfManaged PhoneAccount: " + ACCOUNT_ID);
        } catch (Throwable t) {
            Log.w(TAG, "PhoneAccount registration warning: " + t.getMessage());
        }
    }

    @Override
    public Connection onCreateIncomingConnection(PhoneAccountHandle connectionManagerPhoneAccount, ConnectionRequest request) {
        SovereignVoiceConnection conn = new SovereignVoiceConnection();
        conn.setConnectionProperties(Connection.PROPERTY_SELF_MANAGED);
        conn.setAudioModeIsVoip(true);
        conn.setRinging();
        return conn;
    }

    @Override
    public Connection onCreateOutgoingConnection(PhoneAccountHandle connectionManagerPhoneAccount, ConnectionRequest request) {
        SovereignVoiceConnection conn = new SovereignVoiceConnection();
        conn.setConnectionProperties(Connection.PROPERTY_SELF_MANAGED);
        conn.setAudioModeIsVoip(true);
        Uri addr = request != null ? request.getAddress() : null;
        if (addr != null) {
            conn.setAddress(addr, TelecomManager.PRESENTATION_ALLOWED);
        }
        conn.setActive();
        return conn;
    }

    private static final class SovereignVoiceConnection extends Connection {
        @Override
        public void onAnswer() {
            setActive();
        }

        @Override
        public void onDisconnect() {
            setDisconnected(new DisconnectCause(DisconnectCause.LOCAL));
            destroy();
        }

        @Override
        public void onAbort() {
            setDisconnected(new DisconnectCause(DisconnectCause.CANCELED));
            destroy();
        }

        @Override
        public void onReject() {
            setDisconnected(new DisconnectCause(DisconnectCause.REJECTED));
            destroy();
        }
    }
}
