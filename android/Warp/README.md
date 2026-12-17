# Warp for Android (`us.thisness.warp`)

Focused OLED Material 3 + Jetpack Compose remote cockpit for WARP desk input, displays, sound, and room control.

## Tabs
1. **Inputs** — Peer switcher, interactive `#000000` OLED multi-touch trackpad sending 26-byte `WKM1` binary UDP `:48890` packets (1-finger move, tap = left click, 2-finger tap = right click, 2-finger drag = scroll, keyboard bar), and `/dev/uhid` receiver status.
2. **Displays** — 1-tap `Display Off & Mute` / `Wake & Unmute` plus calibrated nits presets (`Night 120`, `Desk 250`, `Day 400`) via WARP `:18433`.
3. **Sound** — Local Sonos Beam Gen 2 UPnP `:1400` volume slider, Mute, Night Sound, Speech Enhancement, and `BeamPixel` (`BLNK` `:18422`) streamer launch.
4. **Room** — Home Assistant Lights (brightness, Kelvin, color presets), Smart Plugs (live wattage + safety locks), and 1-tap Whole-Room Scenes (`Focus`, `Cinema`, `Sleep`).

## Provisioning (Zero Hardcoded Hosts)
Configure via the in-app **Settings** drawer or deterministically via ADB:
```powershell
adb shell am broadcast -n us.thisness.warp/.WarpProvisionReceiver -a us.thisness.warp.ACTION_PROVISION \
  --es peer_name "workstation-1" --es peer_host "192.168.1.10" \
  --es warp_token "<token>" --es ha_url "http://192.168.1.20:8123" --es ha_token "<ha_token>" \
  --es sonos_ip "192.168.1.30"
```

## Build
```powershell
.\gradlew.bat assembleDebug --no-daemon
```
