#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Build and publish PixelWin (.NET 8 WPF single-file) into windows/PixelWin/publish.
    Stages and verifies before touching the live binary, supports rollback, -StageOnly, and -RestartTray.
#>
param(
    [switch]$RestartTray,
    [switch]$StageOnly,
    # Deploy the build an earlier -StageOnly run left in publish_stage instead of publishing again (update.ps1
    # uses this once the mirror window that deferred an update has closed).
    [switch]$DeployStaged,
    # Leave PixelWin.exe.bak in place so update.ps1 can restore it if the restarted tray fails its health check.
    [switch]$KeepBackup,
    # Bundle the .NET runtime into PixelWin.exe (release builds), so users need no .NET 8 Desktop Runtime.
    [switch]$SelfContained
)

$ErrorActionPreference = 'Stop'
# Windows PowerShell 5.1 compatible (update.ps1 runs it from powershell.exe): keep this file ASCII-only, because 5.1
# reads a BOM-less script as ANSI, and run native commands that may write to stderr without letting 'Stop' end it.
# Stop-PixelTray / Move-PixelExeAside: stop the tray but not `PixelWin.exe --mcp` servers or CLI calls.
. (Join-Path $PSScriptRoot 'tray-process.ps1')
$projectDir = Join-Path $PSScriptRoot 'PixelWin'
$publishDir = Join-Path $projectDir 'publish'
$stageDir   = Join-Path $projectDir 'publish_stage'
$stagedExe  = Join-Path $stageDir 'PixelWin.exe'
$liveExe    = Join-Path $publishDir 'PixelWin.exe'
$backupExe  = Join-Path $publishDir 'PixelWin.exe.bak'

if ($DeployStaged) {
    if ($StageOnly) { throw '-DeployStaged and -StageOnly cannot be combined' }
    if (-not (Test-Path $stagedExe)) { throw "No staged build at $stagedExe; run build.ps1 -StageOnly first" }
    Write-Host "==> Reusing staged build $stagedExe (-DeployStaged)"
}
else {
    Write-Host "==> Publishing PixelWin to $stageDir ..."
    if (Test-Path $stageDir) {
        Remove-Item -Recurse -Force $stageDir -ErrorAction SilentlyContinue
    }

    $selfContainedArgs = @('--self-contained', 'false')
    if ($SelfContained) {
        # Compression roughly halves the bundled runtime's size; it applies only to self-contained bundles.
        $selfContainedArgs = @('--self-contained', 'true', '-p:EnableCompressionInSingleFile=true')
    }
    # update.ps1 captures this script's output, and under 'Stop' Windows PowerShell 5.1 then turns any stderr
    # line from dotnet into a terminating error even when the publish succeeds: the exit code decides instead.
    $ErrorActionPreference = 'Continue'
    try {
        & dotnet publish (Join-Path $projectDir 'PixelWin.csproj') `
            -c Release -r win-x64 @selfContainedArgs `
            -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true `
            -o $stageDir
    }
    finally {
        $ErrorActionPreference = 'Stop'
    }
    if ($LASTEXITCODE -ne 0) { throw "dotnet publish failed with exit code $LASTEXITCODE" }
    if (-not (Test-Path $stagedExe)) { throw "Staged executable missing: $stagedExe" }
    # Console front end: waits for each CLI command and passes on its exit code (PixelWin.exe is a GUI-subsystem exe).
    Copy-Item -Path (Join-Path $PSScriptRoot 'pixel.cmd') -Destination $stageDir -Force
}

if ($StageOnly) {
    Write-Host "==> Staged verified build at $stagedExe (-StageOnly)"
    exit 0
}

if ($RestartTray) {
    Write-Host "==> Stopping \PixelWin-Tray ..."
    [void](Invoke-PixelTrayTask '/End')
    Stop-PixelTray
    Start-Sleep -Milliseconds 450
}

New-Item -ItemType Directory -Force -Path $publishDir | Out-Null
if (Test-Path $liveExe) {
    # Rename, not copy: a PixelWin.exe --mcp server (left running, or respawned by its client) locks the live exe
    # against being overwritten, which would fail the swap.
    if (-not (Move-PixelExeAside $liveExe $backupExe)) {
        Copy-Item -Path $liveExe -Destination $backupExe -Force -ErrorAction SilentlyContinue
    }
}

try {
    Copy-Item -Path (Join-Path $stageDir '*') -Destination $publishDir -Recurse -Force
    Remove-Item -Recurse -Force $stageDir -ErrorAction SilentlyContinue
    if ((-not $KeepBackup) -and (Test-Path $backupExe)) {
        Remove-Item -Force $backupExe -ErrorAction SilentlyContinue
    }
}
catch {
    Write-Warning "Swap failed ($($_.Exception.Message)) - rolling back PixelWin.exe"
    if (Test-Path $backupExe) {
        Copy-Item -Path $backupExe -Destination $liveExe -Force -ErrorAction SilentlyContinue
    }
    throw
}

Write-Host "==> Published: $liveExe"
Write-Host "==> Run '$liveExe doctor' to check adb, scrcpy (>= 5.0) and the phone connection."

if ($RestartTray) {
    Write-Host "==> Restarting \PixelWin-Tray ..."
    if (-not (Invoke-PixelTrayTask '/Run')) {
        Start-Process -FilePath $liveExe -ArgumentList '--tray' -WindowStyle Hidden
    }
    Start-Sleep -Milliseconds 900
    Get-Process PixelWin -ErrorAction SilentlyContinue | Select-Object Name, Id, Path
}
