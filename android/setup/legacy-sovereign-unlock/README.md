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
