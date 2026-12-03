using System.IO;
using System.Text.RegularExpressions;

namespace PixelWin.Services;

/// <summary>
/// Why no device is usable, with the next step for the user. Codes, messages and hints are kept
/// identical to PixelPreflight.swift and the preflight helpers in mcp/pixel_mcp.py.
/// </summary>
public sealed record DeviceProblem(string Code, string Message, string Hint)
{
    public string Describe() => $"{Message} {Hint}";
}

/// <summary>Resolved adb / scrcpy paths ("" when missing) and parsed versions (null when unknown).</summary>
public sealed record ToolVersions(
    string AdbPath, Version? AdbVersion, string AdbVersionText,
    string ScrcpyPath, Version? ScrcpyVersion, string ScrcpyVersionText);

/// <summary>
/// Dependency preflight shared by the tray, the CLI (`doctor`) and the agent API: where adb and
/// scrcpy are, which versions they are, and what `adb devices` says about the phone.
/// Pure functions only (no engine state), so they can be tested in isolation.
/// </summary>
public static class PixelPreflight
{
    /// <summary>Every mirror mode passes --hwdec (scrcpy 5.0) and Flex Display needs --flex-display (4.0).</summary>
    public const string MinScrcpyVersion = "5.0";
    /// <summary>`adb mdns services` and TLS wireless debugging discovery need platform-tools 31 or newer.</summary>
    public const string MinAdbVersion = "31.0.0";

    private static readonly Version MinScrcpy = new(5, 0, 0);
    private static readonly Version MinAdb = new(31, 0, 0);

    public const string AdbInstallHint =
        "Install Android platform-tools: winget install Google.PlatformTools. " +
        "Or point the ADB environment variable or \"adb_path\" in ~/.config/pixel/config.json at adb.exe.";
    public const string ScrcpyInstallHint =
        "Install scrcpy 5.0 or newer: winget install Genymobile.scrcpy. " +
        "Or point the SCRCPY environment variable or \"scrcpy_path\" in ~/.config/pixel/config.json at scrcpy.exe.";
    public const string ScrcpyUpgradeHint = "Update scrcpy: winget upgrade Genymobile.scrcpy";
    public const string AdbUpgradeHint = "Update Android platform-tools: winget upgrade Google.PlatformTools";

    private static readonly Regex ScrcpyVersionRegex = new(@"(?m)^\s*scrcpy\s+v?(\d+)\.(\d+)(?:\.(\d+))?", RegexOptions.CultureInvariant);
    private static readonly Regex AdbPlatformToolsRegex = new(@"(?m)^\s*Version\s+(\d+)\.(\d+)\.(\d+)", RegexOptions.CultureInvariant);
    private static readonly Regex AdbBridgeRegex = new(@"Android Debug Bridge version\s+(\d+\.\d+\.\d+)", RegexOptions.CultureInvariant);

    // -------------------------------------------------------------------------
    // Binary resolution
    // -------------------------------------------------------------------------

    /// <summary>
    /// Absolute path of adb.exe / scrcpy.exe, or null when none is installed. Order: the ADB / SCRCPY
    /// environment variable, "adb_path" / "scrcpy_path" from the config file, WinGet, the Android SDK
    /// (adb only), then absolute PATH entries. Never returns a bare name, a relative path or a .cmd shim.
    /// </summary>
    public static string? ResolveBinary(string name, string? configuredPath)
    {
        string exe = name + ".exe";
        foreach (string candidate in BinaryCandidates(name, configuredPath))
        {
            try
            {
                if (IsUsableExe(candidate, exe))
                    return Path.GetFullPath(candidate);
            }
            catch { }
        }
        return null;
    }

    /// <summary>Why an explicit override (environment variable or config key) is not used, or null when it is fine or unset.</summary>
    public static string? OverrideProblem(string name, string? configuredPath)
    {
        string exe = name + ".exe";
        string envKey = name == "adb" ? "ADB" : "SCRCPY";
        string envVal = (Environment.GetEnvironmentVariable(envKey) ?? "").Trim();
        if (envVal.Length > 0 && !SafeIsUsable(ExpandUserPath(envVal), exe))
            return $"{envKey}={RedactHome(envVal)} is not an existing {exe} (absolute path); it is ignored.";
        string cfgVal = (configuredPath ?? "").Trim();
        if (cfgVal.Length > 0 && !SafeIsUsable(ExpandUserPath(cfgVal), exe))
            return $"\"{name}_path\": \"{RedactHome(cfgVal)}\" is not an existing {exe} (absolute path); it is ignored.";
        return null;
    }

    private static bool SafeIsUsable(string path, string exe)
    {
        try { return IsUsableExe(path, exe); } catch { return false; }
    }

    private static bool IsUsableExe(string path, string exe)
    {
        if (string.IsNullOrWhiteSpace(path) || !Path.IsPathFullyQualified(path)) return false;
        if (!path.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)) return false;
        if (!Path.GetFileName(path).Equals(exe, StringComparison.OrdinalIgnoreCase)) return false;
        return File.Exists(path);
    }

    private static IEnumerable<string> BinaryCandidates(string name, string? configuredPath)
    {
        string exe = name + ".exe";
        string envVal = (Environment.GetEnvironmentVariable(name == "adb" ? "ADB" : "SCRCPY") ?? "").Trim();
        if (envVal.Length > 0) yield return ExpandUserPath(envVal);
        string cfgVal = (configuredPath ?? "").Trim();
        if (cfgVal.Length > 0) yield return ExpandUserPath(cfgVal);

        string localAppData = "";
        try { localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData); } catch { }
        if (!string.IsNullOrWhiteSpace(localAppData))
        {
            yield return Path.Combine(localAppData, "Microsoft", "WinGet", "Links", exe);
            string pkgsRoot = Path.Combine(localAppData, "Microsoft", "WinGet", "Packages");
            string prefix = name == "adb" ? "Google.PlatformTools*" : "Genymobile.scrcpy*";
            var found = new List<string>();
            try
            {
                if (Directory.Exists(pkgsRoot))
                {
                    foreach (string pkgDir in Directory.EnumerateDirectories(pkgsRoot, prefix))
                        found.AddRange(Directory.EnumerateFiles(pkgDir, exe, SearchOption.AllDirectories));
                }
            }
            catch { }
            foreach (string f in found) yield return f;
        }

        if (name == "adb")
        {
            foreach (string sdkVar in new[] { "ANDROID_HOME", "ANDROID_SDK_ROOT" })
            {
                string sdk = (Environment.GetEnvironmentVariable(sdkVar) ?? "").Trim();
                if (sdk.Length > 0) yield return Path.Combine(sdk, "platform-tools", exe);
            }
            if (!string.IsNullOrWhiteSpace(localAppData))
                yield return Path.Combine(localAppData, "Android", "Sdk", "platform-tools", exe);
        }

        // PATH last, absolute entries only: a relative entry (or ".") would resolve against the
        // current directory, which may be attacker-writable.
        foreach (string dir in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            string d = dir.Trim().Trim('"');
            if (d.Length == 0) continue;
            bool rooted;
            try { rooted = Path.IsPathFullyQualified(d); } catch { rooted = false; }
            if (rooted) yield return Path.Combine(d, exe);
        }
    }

    /// <summary>
    /// Absolute path of a helper program (ssh.exe, wt.exe) from the given fixed directories, then the
    /// absolute PATH entries, or null. Never a bare name: with UseShellExecute=false, CreateProcess
    /// would search the application directory and the current directory before System32.
    /// </summary>
    public static string? FindOnAbsolutePath(string exe, params string[] preferredDirs)
    {
        var dirs = new List<string>(preferredDirs);
        dirs.AddRange((Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries));
        foreach (string dir in dirs)
        {
            string d = (dir ?? "").Trim().Trim('"');
            if (d.Length == 0) continue;
            try
            {
                if (!Path.IsPathFullyQualified(d)) continue;
                string candidate = Path.Combine(d, exe);
                if (File.Exists(candidate)) return Path.GetFullPath(candidate);
            }
            catch { }
        }
        return null;
    }

    /// <summary>True for a fully qualified path to an existing .exe (the only thing PixelWin starts directly).</summary>
    public static bool IsLaunchableExe(string path)
    {
        try
        {
            return !string.IsNullOrWhiteSpace(path)
                && Path.IsPathFullyQualified(path)
                && path.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)
                && File.Exists(path);
        }
        catch { return false; }
    }

    /// <summary>Expands %VARS% and a leading ~ so config values like "~/platform-tools/adb.exe" work.</summary>
    public static string ExpandUserPath(string value)
    {
        string v = Environment.ExpandEnvironmentVariables(value.Trim().Trim('"'));
        if (v == "~" || v.StartsWith("~/", StringComparison.Ordinal) || v.StartsWith("~\\", StringComparison.Ordinal))
        {
            string home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            v = v.Length == 1 ? home : Path.Combine(home, v[2..]);
        }
        return v;
    }

    /// <summary>Replaces the user's home directory with ~ so reports can be pasted into bug reports.</summary>
    public static string RedactHome(string path)
    {
        if (string.IsNullOrEmpty(path)) return path;
        string home = "";
        try { home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile); } catch { }
        if (home.Length > 1 && path.StartsWith(home, StringComparison.OrdinalIgnoreCase))
            return "~" + path[home.Length..];
        return path;
    }

    // -------------------------------------------------------------------------
    // Versions
    // -------------------------------------------------------------------------

    /// <summary>Parses `scrcpy --version` ("scrcpy 5.0.1 &lt;https://...&gt;"). Null when the text has no version.</summary>
    public static Version? ParseScrcpyVersion(string text)
    {
        var m = ScrcpyVersionRegex.Match(text ?? "");
        if (!m.Success) return null;
        return new Version(int.Parse(m.Groups[1].Value), int.Parse(m.Groups[2].Value),
            m.Groups[3].Success ? int.Parse(m.Groups[3].Value) : 0);
    }

    /// <summary>Parses the platform-tools release from `adb version` ("Version 35.0.2-12147458"). Null when absent.</summary>
    public static Version? ParseAdbVersion(string text)
    {
        var m = AdbPlatformToolsRegex.Match(text ?? "");
        if (!m.Success) return null;
        return new Version(int.Parse(m.Groups[1].Value), int.Parse(m.Groups[2].Value), int.Parse(m.Groups[3].Value));
    }

    /// <summary>True when `adb version` printed its banner at all (very old builds have no "Version" line).</summary>
    public static bool LooksLikeAdb(string text) => AdbBridgeRegex.IsMatch(text ?? "");

    public static bool ScrcpyTooOld(Version? v) => v != null && v < MinScrcpy;
    public static bool AdbTooOld(Version? v) => v != null && v < MinAdb;

    public static string FormatVersion(Version? v) => v == null ? "" : $"{v.Major}.{v.Minor}.{Math.Max(0, v.Build)}";

    /// <summary>The error a mirror start reports instead of launching an unusable scrcpy, or null when it may start.</summary>
    public static string? ScrcpyLaunchBlocker(bool found, Version? version)
    {
        if (!found) return "scrcpy was not found. " + ScrcpyInstallHint;
        if (ScrcpyTooOld(version))
            return $"scrcpy {FormatVersion(version)} found, but Pixel needs scrcpy {MinScrcpyVersion} or newer (--hwdec, --flex-display). {ScrcpyUpgradeHint}";
        return null;
    }

    // -------------------------------------------------------------------------
    // `adb devices` states
    // -------------------------------------------------------------------------

    /// <summary>
    /// Serial and state of one `adb devices [-l]` line. "no permissions (...)" becomes the state
    /// "no permissions". Null for the header and blank lines.
    /// </summary>
    public static (string Serial, string State)? ParseDeviceLine(string rawLine)
    {
        string line = (rawLine ?? "").Trim();
        if (line.Length == 0 || line.StartsWith("List of devices", StringComparison.OrdinalIgnoreCase) || line.StartsWith('*'))
            return null;
        var parts = Regex.Split(line, @"\s+");
        if (parts.Length < 2) return null;
        string state = parts[1];
        if (state == "no" && parts.Length > 2 && parts[2].StartsWith("permissions", StringComparison.OrdinalIgnoreCase))
            state = "no permissions";
        return (parts[0], state);
    }

    public static DeviceProblem AdbNotFound() =>
        new("adb_not_found", "adb (Android platform-tools) was not found.", AdbInstallHint);

    /// <summary>
    /// What `adb devices` says when no device is usable, or null when at least one is online.
    /// Keep the order and wording identical to PixelPreflight.swift and pixel_mcp.py.
    /// </summary>
    public static DeviceProblem? DiagnoseDevices(bool adbFound, int exitCode, string stdout, string stderr)
    {
        if (!adbFound) return AdbNotFound();
        stdout ??= "";
        stderr ??= "";
        if (exitCode != 0 && !stdout.Contains("List of devices", StringComparison.OrdinalIgnoreCase))
        {
            string detail = exitCode == -2 ? "timed out" : FirstLine(stderr);
            if (detail.Length == 0) detail = $"exit code {exitCode}";
            return new DeviceProblem("adb_failed", $"adb is installed but 'adb devices' failed: {detail}.",
                "Run 'adb kill-server', then reconnect. If it keeps failing, reinstall Android platform-tools.");
        }

        var states = new List<string>();
        foreach (string line in stdout.Split('\n'))
        {
            if (ParseDeviceLine(line) is { } entry) states.Add(entry.State);
        }
        if (states.Contains("device")) return null;
        if (states.Contains("unauthorized") || states.Contains("authorizing"))
            return new DeviceProblem("device_unauthorized",
                "The phone is connected but USB debugging is not authorized for this computer.",
                "Unlock the phone and accept the 'Allow USB debugging?' prompt (tick 'Always allow from this computer'). " +
                "No prompt? Developer options > Revoke USB debugging authorizations, then replug the cable.");
        if (states.Contains("no permissions"))
            return new DeviceProblem("device_no_permissions",
                "The phone is connected but this user has no permission to open it (USB permissions).",
                "Linux: install udev rules for Android devices (for example the android-udev-rules package), add your user to the plugdev group, then replug. " +
                "Elsewhere: replug the cable and accept the prompt on the phone.");
        if (states.Contains("offline"))
            return new DeviceProblem("device_offline",
                "The phone is attached but adb reports it offline.",
                "Replug the USB cable, or toggle USB debugging off and on in Developer options; for Wireless debugging run reconnect.");
        string? mode = states.FirstOrDefault(s => s is "recovery" or "sideload" or "bootloader" or "rescue");
        if (mode != null)
            return new DeviceProblem("device_wrong_mode",
                $"The phone is in {mode} mode, not booted into Android.",
                "Boot the phone into Android, then reconnect.");
        return new DeviceProblem("no_device_found",
            "Pixel not found on USB, LAN mDNS, or Tailscale.",
            "Connect the phone by USB and turn on Developer options > USB debugging, or set lan_ip / tailscale_ip in ~/.config/pixel/config.json for Wireless debugging.");
    }

    /// <summary>Problems worth a banner without the user asking (an absent phone alone is not).</summary>
    public static bool IsActionable(DeviceProblem? p) => p != null && p.Code != "no_device_found";

    private static string FirstLine(string text)
    {
        foreach (string l in text.Split('\n'))
        {
            string t = l.Trim();
            if (t.Length > 0) return t.Length > 200 ? t[..200] : t;
        }
        return "";
    }
}
