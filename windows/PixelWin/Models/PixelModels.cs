using System.Text.Json.Serialization;

namespace PixelWin.Models;

public enum MirrorMode
{
    ScreenOff,
    ScreenOn,
    FlexDisplay,
    Webcam
}

public static class MirrorModeExtensions
{
    public static string DisplayLabel(this MirrorMode mode) => mode switch
    {
        MirrorMode.ScreenOff => "Mirror (Screen Off)",
        MirrorMode.ScreenOn => "Mirror (Screen On)",
        MirrorMode.FlexDisplay => "Flex Display",
        MirrorMode.Webcam => "1080p60 Cam",
        _ => mode.ToString()
    };

    public static string ShortLabel(this MirrorMode mode) => mode switch
    {
        MirrorMode.ScreenOff => "Screen Off",
        MirrorMode.ScreenOn => "Screen On",
        MirrorMode.FlexDisplay => "Flex",
        MirrorMode.Webcam => "Camera",
        _ => mode.ToString()
    };

    public static string CliName(this MirrorMode mode) => mode switch
    {
        MirrorMode.ScreenOff => "screenOff",
        MirrorMode.ScreenOn => "screenOn",
        MirrorMode.FlexDisplay => "flexDisplay",
        MirrorMode.Webcam => "webcam",
        _ => "screenOff"
    };

    /// <summary>
    /// The pixel_sessions `session` value for this mode. MCP/REST payloads report active_mirror in this
    /// vocabulary on all three servers, so an agent can pass it straight back to pixel_sessions.
    /// </summary>
    public static string SessionName(this MirrorMode mode) => mode switch
    {
        MirrorMode.ScreenOff => "screen_off_mirror",
        MirrorMode.ScreenOn => "mirror",
        MirrorMode.FlexDisplay => "flex_display",
        MirrorMode.Webcam => "webcam",
        _ => "screen_off_mirror"
    };
}

public sealed class PixelNotificationItem
{
    [JsonPropertyName("id")]
    public string Id { get; init; } = "";

    [JsonPropertyName("key")]
    public string Key { get; init; } = "";

    [JsonPropertyName("package")]
    public string Package { get; init; } = "";

    [JsonPropertyName("app")]
    public string App { get; init; } = "";

    [JsonPropertyName("title")]
    public string Title { get; init; } = "";

    [JsonPropertyName("text")]
    public string Text { get; init; } = "";

    [JsonIgnore]
    public string AppUpper => string.IsNullOrWhiteSpace(App) ? "SYSTEM" : App.ToUpperInvariant();

    [JsonIgnore]
    public bool HasText => !string.IsNullOrWhiteSpace(Text);

    [JsonIgnore]
    public bool HasPackage => !string.IsNullOrWhiteSpace(Package);

    [JsonIgnore]
    public bool CanDismiss => !string.IsNullOrWhiteSpace(Key);
}

public sealed class PixelTelemetry
{
    public bool Connected { get; set; }
    public string Serial { get; set; } = "";
    public string TransportLabel { get; set; } = "Offline";
    public int BatteryLevel { get; set; } = -1;
    public string ChargingLabel { get; set; } = "";
    public double TempC { get; set; }
    public bool Locked { get; set; }
    public bool ScreenOn { get; set; }
    public bool WarpPeerRunning { get; set; }
    public List<PixelNotificationItem> Notifications { get; set; } = new();
    public DateTime UpdatedUtc { get; set; } = DateTime.UtcNow;
}

// Serialized into MCP/REST payloads: snake_case keys, same as PixelAgentServer.swift and pixel_mcp.py.
public sealed class DeskPresenceSnapshot
{
    [JsonPropertyName("running")]
    public bool Running { get; set; }

    [JsonPropertyName("enabled")]
    public bool Enabled { get; set; } = true;

    [JsonPropertyName("pixel_seen")]
    public bool PixelSeen { get; set; }

    [JsonPropertyName("pixel_rssi")]
    public double PixelRssi { get; set; } = -127;

    [JsonPropertyName("pixel_docked")]
    public bool PixelDocked { get; set; }

    [JsonIgnore]
    public string LastEvent { get; set; } = "";
}

public sealed class BeamPixelAudioState
{
    [JsonPropertyName("reachable")]
    public bool Reachable { get; set; }

    [JsonPropertyName("streaming")]
    public bool Streaming { get; set; }

    [JsonPropertyName("connecting")]
    public bool Connecting { get; set; }

    [JsonPropertyName("route")]
    public string Route { get; set; } = "";

    [JsonPropertyName("status")]
    public string Status { get; set; } = "";
}

public sealed class PixelBridgeConfig
{
    [JsonPropertyName("device_serial")]
    public string DeviceSerial { get; set; } = "";

    [JsonPropertyName("usb_serial")]
    public string UsbSerial { get; set; } = "";

    [JsonPropertyName("lan_ip")]
    public string LanIp { get; set; } = "";

    [JsonPropertyName("tailscale_ip")]
    public string TailscaleIp { get; set; } = "";

    [JsonPropertyName("tailscale_dns")]
    public string TailscaleDns { get; set; } = "";

    [JsonPropertyName("adb_port")]
    public int AdbPort { get; set; } = 5555;

    [JsonPropertyName("tasker_port")]
    public int TaskerPort { get; set; } = 1821;

    /// <summary>User-only: Tasker bridge auth, "bearer" (default, legacy) or "hmac" (signed requests; the token never crosses the wire).</summary>
    [JsonPropertyName("tasker_auth")]
    public string TaskerAuth { get; set; } = "bearer";

    /// <summary>User-only: also use lan_ip for the Tasker bridge (plain HTTP). Only honoured with tasker_auth "hmac". Off by default.</summary>
    [JsonPropertyName("tasker_allow_lan")]
    public bool TaskerAllowLan { get; set; } = false;

    [JsonPropertyName("portal_http_port")]
    public int PortalHttpPort { get; set; } = 8080;

    [JsonPropertyName("portal_ws_port")]
    public int PortalWsPort { get; set; } = 8081;

    [JsonPropertyName("termux_ssh_port")]
    public int TermuxSshPort { get; set; } = 8022;

    [JsonPropertyName("termux_user")]
    public string TermuxUser { get; set; } = "";

    [JsonPropertyName("default_scrcpy_codec")]
    public string DefaultScrcpyCodec { get; set; } = "av1";

    /// <summary>User-only: absolute path of adb.exe when it is not found automatically (the ADB environment variable wins).</summary>
    [JsonPropertyName("adb_path")]
    public string AdbPath { get; set; } = "";

    /// <summary>User-only: absolute path of scrcpy.exe when it is not found automatically (the SCRCPY environment variable wins).</summary>
    [JsonPropertyName("scrcpy_path")]
    public string ScrcpyPath { get; set; } = "";

    /// <summary>User-only: show unredacted notification text in the tray UI and CLI. Off by default.</summary>
    [JsonPropertyName("unredacted_notifications")]
    public bool UnredactedNotifications { get; set; } = false;

    [JsonPropertyName("warpkm_peers")]
    public string WarpkmPeers { get; set; } = "";

    [JsonPropertyName("agent_mcp_enabled")]
    public bool AgentMcpEnabled { get; set; } = true;

    [JsonPropertyName("agent_mcp_port")]
    public int AgentMcpPort { get; set; } = 18434;

    [JsonPropertyName("agent_remote_token")]
    public string AgentRemoteToken { get; set; } = "";

    [JsonPropertyName("agent_allow_input")]
    public bool AgentAllowInput { get; set; } = true;

    [JsonPropertyName("agent_allow_file_transfer")]
    public bool AgentAllowFileTransfer { get; set; } = true;

    /// <summary>User-only: lets pixel_sessions start the phone camera (webcam session). Off by default.</summary>
    [JsonPropertyName("agent_allow_camera")]
    public bool AgentAllowCamera { get; set; } = false;

    /// <summary>User-only: lets agents toggle Wi-Fi/Bluetooth and change the ADB transport (connect_wireless, switch_usb, pin_serial).</summary>
    [JsonPropertyName("agent_allow_connection_changes")]
    public bool AgentAllowConnectionChanges { get; set; } = true;

    /// <summary>User-only: lets pixel_config / pixel_adb_connection change which device is targeted.</summary>
    [JsonPropertyName("agent_allow_device_config")]
    public bool AgentAllowDeviceConfig { get; set; } = false;

    /// <summary>User-only: directory pixel_files may read from and write to (default ~/Pixel/Transfers).</summary>
    [JsonPropertyName("transfer_dir")]
    public string TransferDir { get; set; } = "";

    /// <summary>User-only: lets pixel_mesh_command set_host / remove_host change mesh_hosts. Off by default.</summary>
    [JsonPropertyName("agent_allow_mesh_config")]
    public bool AgentAllowMeshConfig { get; set; } = false;

    /// <summary>User-only: hand agents unredacted notification text (independent of unredacted_notifications). Off by default.</summary>
    [JsonPropertyName("agent_unredacted_notifications")]
    public bool AgentUnredactedNotifications { get; set; } = false;

    /// <summary>User-only: mask digit codes (one-time codes) in notification text handed to agents. On by default.</summary>
    [JsonPropertyName("agent_mask_notification_codes")]
    public bool AgentMaskNotificationCodes { get; set; } = true;

    /// <summary>
    /// User-only: "read_only" (default) lets agents read state only; "full" also allows the tools and
    /// actions that change the phone or the config. Any other value means read_only.
    /// </summary>
    [JsonPropertyName("agent_tool_profile")]
    public string AgentToolProfile { get; set; } = "read_only";

    [JsonPropertyName("mesh_hosts")]
    public Dictionary<string, string> MeshHosts { get; set; } = new();

    /// <summary>User-only: https origins (scheme://host[:port]) that may receive the mesh bearer token in probe_status.</summary>
    [JsonPropertyName("mesh_token_origins")]
    public List<string> MeshTokenOrigins { get; set; } = new();

    [JsonIgnore]
    public string EffectiveSerial => !string.IsNullOrWhiteSpace(DeviceSerial) ? DeviceSerial : UsbSerial;
}

public sealed class PixelWinPrefs
{
    public bool MirrorIncludesAudio { get; set; } = false;
    public string VideoCodec { get; set; } = "av1";
}

public sealed class UpdaterSnapshot
{
    public string Status { get; set; } = "unknown";
    public string CurrentSha { get; set; } = "";
    public string RemoteSha { get; set; } = "";
    public bool PendingRestart { get; set; }
    public string LastError { get; set; } = "";
    public string LastCheckedUtc { get; set; } = "";
    public string LastUpdatedUtc { get; set; } = "";
}
