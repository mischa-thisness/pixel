// Garmin Connect IQ (#1 Glance) Split-Key Mac Unlock App — Monkey C (SDK 7.4.3+ / 8.x)
// Target: Garmin fenix 9 Pro - 51mm (pairs cleanly with Pixel 10 Pro XL + Tailscale HTTPS `tailscale serve`)
// Stores ONLY K_watch (K_device) and K_auth on the watch — NEVER the Mac password!
// On launch (DOWN -> START from #1 Glance):
//   1. POST https://<mac>.<tailnet>.ts.net:8443/challenge -> receives 16B single-use nonce
//   2. Computes mask = SHA256(K_auth || nonce), masked_share = K_watch XOR mask,
//      mac = HMAC-SHA256(K_auth, "UNLOCK" || nonce || masked_share) using Toybox.Cryptography
//   3. POST /unlock -> Mac root LaunchDaemon verifies IOConsoleLocked == true, decrypts 2-of-2 vault,
//      injects USB HID via Karabiner-DriverKit-VirtualHIDDevice -> watch vibrates double-pulse & exits!

import Toybox.Application;
import Toybox.Attention;
import Toybox.Communications;
import Toybox.Cryptography;
import Toybox.Lang;
import Toybox.System;
import Toybox.WatchUi;

class MacUnlockGlanceApp extends Application.AppBase {
    // Provision locally BEFORE sideloading .prg to GARMIN/APPS/ (NEVER upload keys to Connect IQ Store!)
    // Never commit provisioned values: CI fails when these two constants hold anything but the placeholders.
    const MAC_BASE_URL = "https://studio-mac.your-tailnet.ts.net:8443";
    const K_WATCH_HEX  = "REPLACE_WITH_K_DEVICE_HEX_FROM_PROVISION";
    const K_AUTH_HEX   = "REPLACE_WITH_K_AUTH_HEX_FROM_PROVISION";

    function initialize() {
        AppBase.initialize();
    }

    function onStart(state as Dictionary?) as Void {
        requestChallenge("UNLOCK");
    }

    function hexToBytes(hex as String) as ByteArray {
        var out = []b;
        for (var i = 0; i < hex.length(); i += 2) {
            out.add(hex.substring(i, i + 2).toNumberWithBase(16));
        }
        return out;
    }

    function bytesToHex(arr as ByteArray) as String {
        var s = "";
        for (var i = 0; i < arr.size(); i++) {
            s += arr[i].format("%02x");
        }
        return s;
    }

    function requestChallenge(action as String) as Void {
        Communications.makeWebRequest(
            MAC_BASE_URL + "/challenge",
            {},
            {
                :method => Communications.HTTP_REQUEST_METHOD_POST,
                :headers => { "Content-Type" => Communications.REQUEST_CONTENT_TYPE_JSON },
                :responseType => Communications.HTTP_RESPONSE_CONTENT_TYPE_JSON
            },
            method(:onChallengeResponse)
        );
    }

    function onChallengeResponse(responseCode as Number, data as Dictionary or String or Null) as Void {
        if (responseCode != 200 || !(data instanceof Dictionary)) {
            buzzError();
            return;
        }
        var nonceHex = data["nonce"] as String;
        var nonceBytes = hexToBytes(nonceHex);
        var kWatch = hexToBytes(K_WATCH_HEX);
        var kAuth = hexToBytes(K_AUTH_HEX);

        // mask = SHA256(K_auth || nonce)
        var sha = new Cryptography.Hash({ :algorithm => Cryptography.HASH_SHA256 });
        sha.update(kAuth);
        sha.update(nonceBytes);
        var mask = sha.digest();

        // masked_share = K_watch XOR mask
        var masked = []b;
        for (var i = 0; i < 32; i++) {
            masked.add(kWatch[i] ^ mask[i]);
        }

        // mac = HMAC-SHA256(K_auth, "UNLOCK" || nonce || masked_share)
        var hmac = new Cryptography.HashBasedMessageAuthenticationCode({
            :algorithm => Cryptography.HASH_SHA256,
            :key => kAuth
        });
        hmac.update([0x55, 0x4E, 0x4C, 0x4F, 0x43, 0x4B]b); // "UNLOCK"
        hmac.update(nonceBytes);
        hmac.update(masked);
        var macHex = bytesToHex(hmac.digest());

        Communications.makeWebRequest(
            MAC_BASE_URL + "/unlock",
            {
                "nonce" => nonceHex,
                "masked_share" => bytesToHex(masked),
                "mac" => macHex
            },
            {
                :method => Communications.HTTP_REQUEST_METHOD_POST,
                :headers => { "Content-Type" => Communications.REQUEST_CONTENT_TYPE_JSON },
                :responseType => Communications.HTTP_RESPONSE_CONTENT_TYPE_JSON
            },
            method(:onUnlockResponse)
        );
    }

    function onUnlockResponse(responseCode as Number, data as Dictionary or String or Null) as Void {
        if (responseCode == 200 && Attention has :vibrate) {
            Attention.vibrate([new Attention.VibeProfile(80, 120), new Attention.VibeProfile(0, 80), new Attention.VibeProfile(80, 120)]);
        } else {
            buzzError();
        }
        System.exit();
    }

    function buzzError() as Void {
        if (Attention has :vibrate) {
            Attention.vibrate([new Attention.VibeProfile(100, 400)]);
        }
    }

    function getInitialView() {
        return [new WatchUi.View()];
    }
}
