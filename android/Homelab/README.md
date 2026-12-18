# Homelab Android Companion (`v3.8.0`)

100% native Android (Kotlin + Jetpack Compose Material 3 + Jetpack Glance Material You + Quick Settings `TileService` + Foreground Signed-BLE Presence & Tailscale HTTP Bridge) companion APK (package `us.thisness.sovereigndeck`, launcher name **Homelab**).

## Material You Cockpit
1. **Stack** — Always-on homelab telemetry (WAN latency, hypervisor thermals, AdGuard DNS pause/resume, Wi-Fi AP, NanoKVM, Wake-on-LAN).
2. **Lights** — Master power, live room wattage pill, 3×2 scene presets (`Night`, `Dim`, `Cozy`, `Bright`, `Daylight`, `Ember`), brightness & warm-to-cool Kelvin gradient sliders, 8 tone/color swatches, full interactive Hue/Saturation RGB color picker, Light Group toggles, ESPHome hardware config, and **24/7 Home Assistant Schedules**.
3. **Plugs** — Room live draw (`W`, `A`, `V`, daily `kWh`/`$`, projected `$/mo`, 15A circuit headroom bar), interactive multi-window (`6h`/`24h`/`48h`/`7d`) stacked **Power Usage Histogram**, Safety Locks, Auto-Off timers, 5s power-cycle reboot, `Vampire Off (<5W)`, indicator LED blackout, and HA Entity Explorer.
4. **Devices** — Master **Display Off & Mute All** synced with native **Android Bedtime Mode** (mutes workstations & Sonos, turns off all displays, and turns off all Home Assistant lights automatically when Bedtime activates, with persisted `Sync Android Bedtime` & `Turn Off Lights` toggles), independent per-device **Screen Off / Wake**, **Mute / Unmute**, **Off+Mute**, **Lock**, and **Pause Proximity Lock** controls for each workstation, direct Sonos Beam Gen 2 UPnP volume slider & EQ, and high-fidelity local DeskBeacon & `:1822` bridge telemetry (BLE RSSI/packets, Wireless ADB TLS port + 1-tap `Heal ADB`, local mute/DND/lock).
5. **Hub** — **Peer Activity Monitor** (live cross-machine Antigravity jobs, SSH sessions & 1-tap Kill), on-device Antigravity runtime controls, 1-tap widget pinner, and runtime endpoint/token provisioning.

## Widgets & Quick Settings Tiles
- **9 Home-Screen Widgets:** `Life & Standing Intents (4×2)`, `Homelab Stack (4×2)`, `Room Lights (4×2)`, `Smart Plugs & Power (4×2)`, `Display Off & Mute (2×1)`, `Sonos Beam & Desk Audio (4×2)`, `Homelab Remote Deck (4×2)`, `Ask Antigravity Bar (4×1)`, and `Peer Activity Monitor (4×2)`.
- **7 Quick Settings Tiles:** `Antigravity`, `Screen Agent Orb`, `Room Lights`, `Display Off & Mute`, `BookCast`, `Mac Virtual`, and `Mac Res`.

## Build & Provisioning
- Persistent signing keystore lives outside git at `~/.config/sovereigndeck/keystore.properties` (preserving package `us.thisness.sovereigndeck` for in-place `adb install -r` upgrades).
- All personal endpoints, peer names, and secrets (`mesh_token`, HMAC `secret.hex`, `:1822` `bridge_token`, `ha_token`, `sonos_ip`, `homelab_api_url`, `mac_mesh_url`, `win_mesh_url`, `server_mesh_url`, `bookcast_url`, `apollo_url`, `voice_bridge_url`) are stored strictly at runtime in app-private storage (zero personal data in git or APK) and provisioned via authenticated `POST :1822/provision` or ADB `ProvisionReceiver`.
- Build & hot-update in place over ADB:
  ```powershell
  .\gradlew.bat assembleDebug --no-daemon
  adb install -r app\build\outputs\apk\debug\app-debug.apk
  ```
