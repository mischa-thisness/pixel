# Legacy sovereign unlock (macOS, optional)

Unlocks a locked Mac from the phone or a Garmin watch with a 2-of-2 split key: the Mac holds
`K_mac` and the encrypted login password, the phone/watch holds `K_device` and `K_auth`. A root
LaunchDaemon types the password through the Karabiner virtual HID keyboard. This component is not
used by Pixel.app, PixelWin or the MCP server.

## Install

Needs Xcode Command Line Tools (to build the three helpers) and Karabiner-DriverKit-VirtualHIDDevice.

```bash
./install_daemon.sh
sudo /usr/bin/python3 -I "/Library/Application Support/SovereignUnlock/unlock_daemon.py" --provision
```

The installer builds `crypto_gcm`, `lock_state_probe` and `vhid_injector` from the sources in this
folder, signs them (ad hoc, or with `SOVEREIGN_CODESIGN_IDENTITY`) and installs them with
`unlock_daemon.py` into `/Library/Application Support/SovereignUnlock` (root:wheel). The vault lives
in `/var/db/sovereign-unlock/vault.json` (root:wheel 0600). The LaunchDaemon runs only those copies,
so the auto-updater pulling this repository never changes what runs as root. Re-run
`install_daemon.sh` to deploy a newer version on purpose.

When started as root, `unlock_daemon.py --serve` refuses to run (exit 78, see
`/var/log/sovereign-unlock.err.log`) if the script, a helper or the vault directory is not root-owned
or is writable by group or others.

## Port

The daemon listens on `127.0.0.1:18443`; expose it inside the tailnet only on HTTPS port **8445**:

```bash
/Applications/Tailscale.app/Contents/MacOS/Tailscale serve --bg --https=8445 http://127.0.0.1:18443
```

8443 is the Pixel Peer Mesh and 8444 BookCast on the same Mac, so the unlock daemon must not use
either. Never use `tailscale funnel`.

## Keyboard layout

`vhid_injector` types with US-ANSI key codes. It refuses (exit 18, HTTP 500 with
`"reason": "unsupported_keyboard_layout"`) unless the login window layout in
`/Library/Preferences/com.apple.HIToolbox.plist` is US or ABC, so a non-US layout never costs you
failed login attempts. Check with `sudo "/Library/Application Support/SovereignUnlock/bin/vhid_injector" --check-layout`.
If your password only uses keys that sit at the same place on your layout, install with
`SOVEREIGN_UNLOCK_ALLOW_ANY_LAYOUT=1 ./install_daemon.sh` to skip the check. When the screen unlocks
(for example by Touch ID) after the password was typed but before Return, the injector exits 19 and
the daemon answers 500 `"reason": "return_not_sent"` instead of reporting success.

## Protocol

| Route | Auth | Result |
|---|---|---|
| `GET /health` | none | `{"ok": true}` only (no lock, clamshell or display state, no helper run) |
| `POST /challenge` | none | single-use 16-byte nonce, valid 10 s (stateless: a flood of challenges cannot push out yours) |
| `POST /status` | `HMAC(K_auth, "STATUS" ‖ nonce)` | lock, clamshell and display state |
| `POST /lock` | `HMAC(K_auth, "LOCK" ‖ nonce)` | locks the Mac |
| `POST /unlock` | `HMAC(K_auth, "UNLOCK" ‖ nonce ‖ masked_share)` | types the password if the screen is locked |

The MAC is verified before anything is counted: only authenticated unlocks use up the budget of
3 per 5 minutes, so wrong-MAC requests cannot lock the owner out. The server is threaded, applies a
10 s socket timeout, accepts at most 16 connections at once and runs one unlock at a time.
`unlock_daemon.py --self-test-protocol` checks all of this with stubbed helpers on any OS (CI runs it).

## Garmin watch app

`garmin-ciq/UnlockGlanceApp.mc` reads the Mac URL and both keys from
`garmin-ciq/resources/properties.xml`, which is gitignored. Copy
`resources/properties.xml.example`, paste the values printed by `--provision`, build and sideload the
`.prg`. Do not add a `settings.xml` for these properties: that would sync the keys through the
Garmin Connect app. Opening the app shows *Unlock Mac?*; nothing is sent until you press START on
that screen. CI fails if a tracked file holds real values in the key slots.

## Uninstall

```bash
./uninstall_daemon.sh                 # keeps the vault
./uninstall_daemon.sh --purge-vault   # also deletes /var/db/sovereign-unlock
```

`--remove-karabiner-daemon` also removes the Karabiner daemon's LaunchDaemon. Remove the
`tailscale serve` mapping and the keys on the phone/watch yourself.

## Upgrading from an earlier version

Earlier versions ran `unlock_daemon.py` and `bin/*` as root straight from this checkout and kept
the vault in `~/.config/sovereign-unlock`. After updating, the old LaunchDaemon refuses to start
(the checkout is not root-owned). Run `./install_daemon.sh` once: it installs the root-owned copies,
moves an existing vault to `/var/db/sovereign-unlock` and rewrites the LaunchDaemon. No
re-provisioning is needed. Delete any old `bin/` helper binaries from the checkout afterwards.

Watch builds from before this change had the keys in `UnlockGlanceApp.mc` itself and unlocked as
soon as the app opened. Move your two values into `resources/properties.xml`, rebuild and sideload
again. The phone/watch side of the HTTP protocol is unchanged; `GET /health` no longer returns the
lock state (use the authenticated `POST /status`).

Earlier versions told you to serve the daemon on tailnet port 8443, which collides with the Peer
Mesh. Check `tailscale serve status`; if 8443 maps to `127.0.0.1:18443`, run
`tailscale serve --https=8443 off`, serve it on 8445 as above, set `macBaseUrl` to `:8445` and
re-sideload the watch app.
