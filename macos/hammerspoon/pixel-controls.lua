-- Extracted from ~/.hammerspoon/init.lua (Section 7: Pixel 10 Pro XL & AirPods Handoff)
-- UNSUPPORTED EXAMPLE: not installed, tested or kept in step with the apps; adapt it to your setup.
-- Requires scrcpy 5.0+ (--hwdec, --flex-display, --new-display) at /opt/homebrew/bin/scrcpy;
-- an older scrcpy exits immediately. Run `pixel doctor` to check the installed version.
-- Uses `hyper` (modifier table) and `agentHUD(text, seconds)` from your init.lua when it defines
-- them; otherwise the fallbacks below are used.

hyper = hyper or { "cmd", "alt", "ctrl", "shift" }
agentHUD = agentHUD or function(text, seconds)
  hs.alert.show(text, seconds or 1.5)
end

-- 7. Pixel 10 Pro XL Sovereign Controls & AirPods Pro Bidirectional Handoff
local function readJSONFile(path)
  local f = io.open(path, "r")
  if not f then return {} end
  local raw = f:read("*a")
  f:close()
  return hs.json.decode(raw) or {}
end

-- Same files the apps read: ~/.config/pixel/ when the file exists there, else the legacy
-- ~/.config/pixel-bridge/ copy (never both).
local function pixelConfigFile(name)
  local home = os.getenv("HOME")
  local primary = home .. "/.config/pixel/" .. name
  local f = io.open(primary, "r")
  if f then
    f:close()
    return readJSONFile(primary)
  end
  return readJSONFile(home .. "/.config/pixel-bridge/" .. name)
end

local function pixelBridgeCfg()
  return pixelConfigFile("config.json"), pixelConfigFile("secrets.json")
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

-- airpods_mac is passed to blueutil as one argument (never through a shell) and must look like a
-- Bluetooth address (AA:BB:CC:DD:EE:FF, ':' or '-' separators).
local function validAirPodsMac(cfg)
  local mac = type(cfg.airpods_mac) == "string" and cfg.airpods_mac or ""
  if mac:match("^%x%x[:-]%x%x[:-]%x%x[:-]%x%x[:-]%x%x[:-]%x%x$") then return mac end
  return nil
end

-- Tasker HTTP bridge transport, same rules as the apps (see the README, "Tasker clipboard bridge"):
-- plain HTTP only to tailscale_ip when it is an IPv4 literal in 100.64.0.0/10 or an IPv6 literal in
-- fd7a:115c:a1e0::/48; lan_ip (a private IPv4 literal) only with tasker_allow_lan = true AND
-- tasker_auth = "hmac". "bearer" (default) sends the token; "hmac" sends only a signature.
local function ipv4Octets(s)
  if type(s) ~= "string" then return nil end
  local a, b, c, d = s:match("^(%d+)%.(%d+)%.(%d+)%.(%d+)$")
  if not a then return nil end
  local out = {}
  for _, p in ipairs({ a, b, c, d }) do
    if #p > 3 or (#p > 1 and p:sub(1, 1) == "0") or tonumber(p) > 255 then return nil end
    out[#out + 1] = tonumber(p)
  end
  return out
end

local function tailnetIPv6(s)
  if type(s) ~= "string" or not s:match("^[%x:]+$") or s:find(":::", 1, true) then return nil end
  local lower = s:lower()
  if lower:sub(1, 15) ~= "fd7a:115c:a1e0:" then return nil end
  return "[" .. lower .. "]"
end

local function taskerAuthMode(cfg)
  local mode = type(cfg.tasker_auth) == "string" and cfg.tasker_auth:lower():match("^%s*(.-)%s*$") or ""
  if mode == "" then return "bearer" end
  if mode == "bearer" or mode == "hmac" then return mode end
  return "hmac"
end

local function taskerHosts(cfg)
  local hosts = {}
  local ts = ipv4Octets(cfg.tailscale_ip)
  if ts and ts[1] == 100 and ts[2] >= 64 and ts[2] <= 127 then
    hosts[#hosts + 1] = cfg.tailscale_ip
  elseif tailnetIPv6(cfg.tailscale_ip) then
    hosts[#hosts + 1] = tailnetIPv6(cfg.tailscale_ip)
  end
  if cfg.tasker_allow_lan == true and taskerAuthMode(cfg) == "hmac" then
    local o = ipv4Octets(cfg.lan_ip)
    if o and (o[1] == 10 or (o[1] == 172 and o[2] >= 16 and o[2] <= 31) or (o[1] == 192 and o[2] == 168))
       and cfg.lan_ip ~= hosts[1] then
      hosts[#hosts + 1] = cfg.lan_ip
    end
  end
  return hosts
end

local function taskerPort(cfg)
  local p = cfg.tasker_port
  if type(p) == "number" and p == math.floor(p) and p >= 1 and p <= 65535 then return math.floor(p) end
  return 1821
end

local function taskerHeaders(cfg, sec, method, path, body)
  local token = type(sec.tasker_token) == "string" and sec.tasker_token or ""
  local headers = { ["Content-Type"] = "application/json" }
  if token == "" then return headers end
  if taskerAuthMode(cfg) == "bearer" then
    headers["Authorization"] = "Bearer " .. token
    headers["X-Token"] = token
    return headers
  end
  local ts = tostring(os.time())
  local nonce = hs.host.uuid():gsub("-", ""):lower()
  local msg = table.concat({ method, path, ts, nonce, hs.hash.SHA256(body):lower() }, "\n")
  headers["X-Pixel-Auth"] = "hmac-sha256-v1"
  headers["X-Pixel-Timestamp"] = ts
  headers["X-Pixel-Nonce"] = nonce
  headers["X-Pixel-Signature"] = hs.hash.hmacSHA256(token, msg):lower()
  return headers
end

-- POSTs "{}" to the first allowed Tasker host; callback(code) gets the HTTP status, or nil when no
-- host is allowed.
local function taskerPost(cfg, sec, path, callback)
  local hosts = taskerHosts(cfg)
  if #hosts == 0 then
    if callback then callback(nil) end
    return
  end
  local body = "{}"
  hs.http.asyncPost(
    string.format("http://%s:%d%s", hosts[1], taskerPort(cfg), path),
    body,
    taskerHeaders(cfg, sec, "POST", path, body),
    function(code) if callback then callback(code) end end
  )
end

function claimAirPodsOnMac()
  local cfg, sec = pixelBridgeCfg()
  local mac = validAirPodsMac(cfg)
  if not mac then
    agentHUD("Set airpods_mac (AA:BB:CC:DD:EE:FF) in ~/.config/pixel/config.json first", 2.5)
    return
  end
  taskerPost(cfg, sec, "/airpods/disconnect", nil)
  -- The follow-up script is a constant: no config value is interpolated into shell text.
  hs.task.new("/opt/homebrew/bin/blueutil", function()
    hs.task.new("/bin/zsh", nil, { "-lc", [[
      for i in {1..16}; do
        OUT=$(/opt/homebrew/bin/SwitchAudioSource -a -t output | grep -i "AirPods" | head -n 1)
        if [ -n "$OUT" ]; then
          /opt/homebrew/bin/SwitchAudioSource -t output -s "$OUT"
          /opt/homebrew/bin/SwitchAudioSource -t input -s "MacBook Pro Microphone"
          break
        fi
        sleep 0.25
      done
    ]] }):start()
  end, { "--connect", mac }):start()
  agentHUD("AirPods Pro -> Mac (48kHz Studio Mic Pinned)", 1.6)
end

function handoffAirPodsToPixel()
  local cfg, sec = pixelBridgeCfg()
  local mac = validAirPodsMac(cfg)
  if mac then
    hs.task.new("/opt/homebrew/bin/blueutil", nil, { "--disconnect", mac }):start()
    hs.task.new("/opt/homebrew/bin/SwitchAudioSource", nil, { "-t", "output", "-s", "MacBook Pro Speakers" }):start()
  end
  if #taskerHosts(cfg) > 0 then
    hs.timer.doAfter(0.45, function()
      taskerPost(cfg, sec, "/airpods/connect", function(code)
        if code == 200 then
          agentHUD("AirPods Pro -> Pixel 10 Pro XL", 1.5)
        else
          agentHUD("Mac disconnected AirPods (Tasker HTTP :" .. tostring(taskerPort(cfg)) .. " status " .. tostring(code) .. ")", 2.2)
        end
      end)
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
