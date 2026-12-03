#!/usr/bin/env pwsh
<#
.SYNOPSIS
    One-time bootstrap to register the \PixelWin-Updater Scheduled Task (5-minute poll + logon)
    and run an immediate build & tray deploy on Windows 11.
#>
param(
    [int]$IntervalMinutes = 5
)

$ErrorActionPreference = 'Stop'

$updateScript = Join-Path $PSScriptRoot 'update.ps1'
$taskName     = 'PixelWin-Updater'

# Always Limited, even from an elevated shell: update.ps1 and build.ps1 live in this user-writable
# checkout, so a Highest task would let anything that can edit them run as administrator.
$runLevel = 'Limited'

$existing = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
if ($existing -and [string]$existing.Principal.RunLevel -eq 'Highest') {
    $isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
        [Security.Principal.WindowsBuiltInRole]::Administrator
    )
    if (-not $isAdmin) {
        throw "\$taskName was registered with RunLevel Highest by an older version. Run this script once from an elevated PowerShell to re-register it as Limited (or delete the task in Task Scheduler)."
    }
    Write-Host "==> Replacing RunLevel Highest task \$taskName with RunLevel Limited..."
}

$psArgs = "-NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$updateScript`""
$action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument $psArgs
$triggerLogon = New-ScheduledTaskTrigger -AtLogOn -User "$env:COMPUTERNAME\$env:USERNAME"
$triggerRepeat = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) `
    -RepetitionInterval (New-TimeSpan -Minutes $IntervalMinutes) `
    -RepetitionDuration (New-TimeSpan -Days 3650)

$principal = New-ScheduledTaskPrincipal `
    -UserId "$env:COMPUTERNAME\$env:USERNAME" `
    -LogonType Interactive `
    -RunLevel $runLevel

$settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable `
    -ExecutionTimeLimit (New-TimeSpan -Minutes 10) `
    -MultipleInstances IgnoreNew

Write-Host "==> Registering Scheduled Task \$taskName (every $IntervalMinutes min + logon, RunLevel=$runLevel)..."
Register-ScheduledTask `
    -TaskName $taskName `
    -Action $action `
    -Trigger @($triggerLogon, $triggerRepeat) `
    -Principal $principal `
    -Settings $settings `
    -Force | Out-Null

Write-Host "==> Running initial update & deploy..."
& $updateScript -Force

$liveExe = Join-Path $PSScriptRoot 'PixelWin\publish\PixelWin.exe'
$liveCli = Join-Path $PSScriptRoot 'PixelWin\publish\pixel.cmd'
if (Test-Path $liveCli) {
    # pixel.cmd waits for the command, so its output does not interleave with the prompt.
    Write-Host "==> Done! Verify status:"
    & $liveCli status
}
elseif (Test-Path $liveExe) {
    Write-Host "==> Done! Verify status:"
    & $liveExe status | Out-Host
}
