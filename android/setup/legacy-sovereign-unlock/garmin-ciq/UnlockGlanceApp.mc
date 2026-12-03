// Garmin Connect IQ (#1 Glance) Split-Key Mac Unlock App — Monkey C (SDK 7.4.3+ / 8.x)
// Target: Garmin fenix 9 Pro - 51mm (pairs cleanly with Pixel 10 Pro XL + Tailscale HTTPS `tailscale serve`)
// Stores ONLY K_watch (K_device) and K_auth on the watch — NEVER the Mac password!
// Keys and the Mac URL are read from resources/properties.xml, which is gitignored: copy
// resources/properties.xml.example, fill it in locally and build. Do NOT add a settings.xml for these
// properties (that would expose them to the Garmin Connect app and Garmin's servers).
// On launch (DOWN -> START from #1 Glance) the app only shows "Unlock Mac?"; nothing is sent until
// START is pressed again on that screen. Then:
//   1. POST https://<mac>.<tailnet>.ts.net:8445/challenge -> receives 16B single-use nonce
//   2. Computes mask = SHA256(K_auth || nonce), masked_share = K_watch XOR mask,
//      mac = HMAC-SHA256(K_auth, "UNLOCK" || nonce || masked_share) using Toybox.Cryptography
//   3. POST /unlock -> Mac root LaunchDaemon verifies IOConsoleLocked == true, decrypts 2-of-2 vault,
//      injects USB HID via Karabiner-DriverKit-VirtualHIDDevice -> watch vibrates double-pulse & exits!

import Toybox.Application;
import Toybox.Application.Properties;
import Toybox.Attention;
import Toybox.Communications;
import Toybox.Cryptography;
import Toybox.Graphics;
import Toybox.Lang;
import Toybox.System;
import Toybox.WatchUi;

class MacUnlockGlanceApp extends Application.AppBase {
    // Provision locally BEFORE sideloading .prg to GARMIN/APPS/ (NEVER upload keys to Connect IQ Store!)
    // Never commit provisioned values: resources/properties.xml is gitignored, and CI fails when a tracked
    // file holds anything but the placeholders in the kWatchHex / kAuthHex slots.

    function initialize() {
        AppBase.initialize();
    }

    function onStart(state as Dictionary?) as Void {
    }

    function prop(key as String) as String {
        var v = Properties.getValue(key);
        return (v instanceof String) ? v as String : "";
    }

    function configured() as Boolean {
        return prop("kWatchHex").length() == 64 && prop("kAuthHex").length() == 64
            && prop("macBaseUrl").find("https://") == 0;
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
        if (!configured()) {
            buzzError();
            return;
        }
        Communications.makeWebRequest(
            prop("macBaseUrl") + "/challenge",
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
        var kWatch = hexToBytes(prop("kWatchHex"));
        var kAuth = hexToBytes(prop("kAuthHex"));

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
            prop("macBaseUrl") + "/unlock",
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
        return [new ConfirmUnlockView(configured()), new ConfirmUnlockDelegate(self)];
    }
}

// "Unlock Mac?" screen: the unlock request is sent only after an explicit START press here.
class ConfirmUnlockView extends WatchUi.View {
    var ready as Boolean;

    function initialize(isReady as Boolean) {
        View.initialize();
        ready = isReady;
    }

    function onUpdate(dc as Graphics.Dc) as Void {
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_BLACK);
        dc.clear();
        dc.drawText(dc.getWidth() / 2, dc.getHeight() / 2, Graphics.FONT_MEDIUM,
            ready ? "Unlock Mac?\nPress START" : "Not provisioned",
            Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
    }
}

class ConfirmUnlockDelegate extends WatchUi.BehaviorDelegate {
    var app as MacUnlockGlanceApp;
    var sent as Boolean = false;

    function initialize(owner as MacUnlockGlanceApp) {
        BehaviorDelegate.initialize();
        app = owner;
    }

    function onSelect() as Boolean {
        if (!sent) {
            sent = true;
            app.requestChallenge("UNLOCK");
        }
        return true;
    }
}
