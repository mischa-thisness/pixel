-- Extracted from ~/.hammerspoon/init.lua (Section 7: Pixel 10 Pro XL & AirPods Handoff)
-- Requires scrcpy 5.0+ (--hwdec, --flex-display, --new-display) at /opt/homebrew/bin/scrcpy;
-- an older scrcpy exits immediately. Run `pixel doctor` to check the installed version.

-- 7. Pixel 10 Pro XL Sovereign Controls & AirPods Pro Bidirectional Handoff
local function readJSONFile(path)
  local f = io.open(path, "r")
  if not f then return {} end
  local raw = f:read("*a")
  f:close()
  return hs.json.decode(raw) or {}
end

local function pixelBridgeCfg()
  local home = os.getenv("HOME")
  return readJSONFile(home .. "/.config/pixel-bridge/config.json"),
         readJSONFile(home .. "/.config/pixel-bridge/secrets.json")
end

function launchPixelFlexDisplay(appPkg)
  local args = {
    "--new-display=1280x960/240", "--flex-display", "--no-vd-destroy-content",
    "--video-codec=h264", "--hwdec=disabled", "--render-driver=opengl",
    "--video-bit-rate=12M", "--max-fps=60", "--audio-dup", "--keyboard=uhid",
    "--turn-screen-off", "--keep-active", "--window-title=Pixel Flex Display"
  }
  if appPkg and appPkg ~= "" then
    table.insert(args, "--no-vd-system-decorations")
    table.insert(args, "--start-app=+" .. appPkg)
  end
  hs.task.new("/opt/homebrew/bin/scrcpy", nil, args):start()
  agentHUD("Pixel 10 Pro XL Flex Display (Safe OpenGL)", 1.5)
end

function launchPixelFullMirror()
  hs.task.new("/opt/homebrew/bin/scrcpy", nil, {
    "--video-codec=h264", "--hwdec=disabled", "--render-driver=opengl",
    "--video-bit-rate=12M", "--max-fps=60", "--keyboard=uhid",
    "--turn-screen-off", "--keep-active", "--power-off-on-close",
    "--window-title=Pixel 10 Pro XL"
  }):start()
  agentHUD("Pixel 10 Pro XL Mirror (Screen Off · Safe OpenGL)", 1.5)
end

function claimAirPodsOnMac()
  local cfg, sec = pixelBridgeCfg()
  local mac = cfg.airpods_mac or ""
  if mac == "" then
    agentHUD("Set airpods_mac in ~/.config/pixel-bridge/config.json first", 2.5)
    return
  end
  local host = (cfg.tailscale_ip and cfg.tailscale_ip ~= "") and cfg.tailscale_ip or (cfg.lan_ip or "")
  if host ~= "" then
    hs.http.asyncPost(
      string.format("http://%s:%d/airpods/disconnect", host, cfg.tasker_port or 1821),
      "{}",
      { ["Authorization"] = "Bearer " .. (sec.tasker_token or ""), ["X-Token"] = sec.tasker_token or "" },
      function() end
    )
  end
  hs.task.new("/bin/zsh", nil, { "-lc", string.format([[
    /opt/homebrew/bin/blueutil --connect %q
    for i in {1..16}; do
      OUT=$(/opt/homebrew/bin/SwitchAudioSource -a -t output | grep -i "AirPods" | head -n 1)
      if [ -n "$OUT" ]; then
        /opt/homebrew/bin/SwitchAudioSource -t output -s "$OUT"
        /opt/homebrew/bin/SwitchAudioSource -t input -s "MacBook Pro Microphone"
        break
      fi
      sleep 0.25
    done
  ]], mac) }):start()
  agentHUD("AirPods Pro -> Mac (48kHz Studio Mic Pinned)", 1.6)
end

function handoffAirPodsToPixel()
  local cfg, sec = pixelBridgeCfg()
  local mac = cfg.airpods_mac or ""
  local host = (cfg.tailscale_ip and cfg.tailscale_ip ~= "") and cfg.tailscale_ip or (cfg.lan_ip or "")
  if mac ~= "" then
    hs.task.new("/bin/zsh", nil, { "-lc", string.format([[
      /opt/homebrew/bin/blueutil --disconnect %q 2>/dev/null || true
      /opt/homebrew/bin/SwitchAudioSource -t output -s "MacBook Pro Speakers" 2>/dev/null || true
    ]], mac) }):start()
  end
  if host ~= "" then
    hs.timer.doAfter(0.45, function()
      hs.http.asyncPost(
        string.format("http://%s:%d/airpods/connect", host, cfg.tasker_port or 1821),
        "{}",
        { ["Authorization"] = "Bearer " .. (sec.tasker_token or ""), ["X-Token"] = sec.tasker_token or "" },
        function(code)
          if code == 200 then
            agentHUD("AirPods Pro -> Pixel 10 Pro XL", 1.5)
          else
            agentHUD("Mac disconnected AirPods (Tasker HTTP :" .. tostring(cfg.tasker_port or 1821) .. " status " .. tostring(code) .. ")", 2.2)
          end
        end
      )
    end)
  else
    agentHUD("AirPods disconnected from Mac", 1.5)
  end
end

function pixelADBKillSwitch()
  hs.task.new("/bin/zsh", nil, { "-lc", "/opt/homebrew/bin/adb usb 2>/dev/null || true; /opt/homebrew/bin/adb kill-server 2>/dev/null || true" }):start()
  agentHUD("ADB Kill-Switch: TCP 5555 Closed & Server Stopped", 2.0)
end

hs.hotkey.bind(hyper, "M", function() launchPixelFlexDisplay("") end)
hs.hotkey.bind(hyper, "F", function() launchPixelFullMirror() end)
hs.hotkey.bind(hyper, "A", function() claimAirPodsOnMac() end)
hs.hotkey.bind(hyper, "P", function() handoffAirPodsToPixel() end)
hs.hotkey.bind(hyper, "K", function() pixelADBKillSwitch() end)
