# Dot-sourced by windows/build.ps1 and windows/update.ps1 (not run on its own). Windows PowerShell 5.1 compatible.
#
# A deploy must stop only the PixelWin tray. `PixelWin.exe --mcp` stdio servers that AI clients keep open, and
# CLI calls such as `PixelWin.exe update` (which may have started this deploy), run the same exe, so
# `Get-Process PixelWin | Stop-Process` would cut them off mid-session. A PixelWin process whose first argument
# is a CLI command is left alone; `toggle` is the exception because it falls through to the tray when none runs.
# Keep the command list in step with CliCommands in windows/PixelWin/Services/PixelIpcServer.cs.

$script:PixelNonTrayArgPattern = '^(--)?(status|mirror|flex|webcam|stop|reconnect|notifications|beam-audio|warp|wake|sleep|lock|desk-presence|update|doctor|mcp|mcp-config|help)$|^-h$'

# First argument after the executable in a Win32 command line ('' when there is none).
function Get-PixelFirstArgument([string]$CommandLine) {
    $cmd = $CommandLine.TrimStart()
    if ($cmd.StartsWith('"')) {
        $end = $cmd.IndexOf('"', 1)
        $rest = if ($end -lt 0) { '' } else { $cmd.Substring($end + 1) }
    }
    else {
        $end = $cmd.IndexOf(' ')
        $rest = if ($end -lt 0) { '' } else { $cmd.Substring($end + 1) }
    }
    $rest = $rest.Trim()
    if ($rest -eq '') { return '' }
    return ($rest -split '\s+', 2)[0].Trim('"')
}

# True when a PixelWin.exe command line belongs to the tray rather than an MCP stdio server or CLI call.
# An unreadable command line (e.g. an elevated tray seen from a non-elevated updater) counts as the tray.
function Test-PixelTrayCommandLine([string]$CommandLine) {
    if ([string]::IsNullOrWhiteSpace($CommandLine)) { return $true }
    return ((Get-PixelFirstArgument $CommandLine) -notmatch $script:PixelNonTrayArgPattern)
}

# Process IDs of running PixelWin tray instances.
function Get-PixelTrayProcessId {
    $procs = @(Get-CimInstance -ClassName Win32_Process -Filter "Name = 'PixelWin.exe'" -ErrorAction SilentlyContinue)
    foreach ($p in $procs) {
        if (Test-PixelTrayCommandLine ([string]$p.CommandLine)) { [int]$p.ProcessId }
    }
}

function Test-PixelTrayRunning {
    return (@(Get-PixelTrayProcessId).Count -gt 0)
}

# Force-stops the PixelWin tray only.
function Stop-PixelTray {
    foreach ($trayPid in @(Get-PixelTrayProcessId)) {
        Stop-Process -Id $trayPid -Force -ErrorAction SilentlyContinue
    }
}

# Runs `schtasks <Action> /TN \PixelWin-Tray` and returns $true when it succeeded. That task exists only when
# Start at Login was turned on from an elevated process (otherwise the HKCU Run key starts the tray), and under
# $ErrorActionPreference = 'Stop' Windows PowerShell 5.1 turns the error schtasks then writes to stderr into a
# terminating error, so a missing task would abort the deploy. Callers fall back to starting the exe themselves.
function Invoke-PixelTrayTask([ValidateSet('/End', '/Run')][string]$Action) {
    $ErrorActionPreference = 'Continue'
    try {
        & schtasks.exe $Action /TN '\PixelWin-Tray' 2>&1 | Out-Null
        return ($LASTEXITCODE -eq 0)
    }
    catch {
        return $false
    }
}

# Renames $Path to $Destination (replacing it when possible); $true on success or when $Path does not exist.
# A running exe cannot be overwritten or deleted but can be renamed, and an MCP stdio server or CLI call still
# running from it is unaffected, so the deploy swaps PixelWin.exe this way instead of copying over it.
function Move-PixelExeAside([string]$Path, [string]$Destination) {
    if (-not (Test-Path $Path)) { return $true }
    Remove-Item -Force $Destination -ErrorAction SilentlyContinue
    try {
        Move-Item -Path $Path -Destination $Destination -Force -ErrorAction Stop
        return $true
    }
    catch {
        return $false
    }
}
