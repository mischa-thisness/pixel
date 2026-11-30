#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Zero-exposure, rollback-safe auto-updater for Windows 11 PixelWin.
    Fast-paths via `git ls-remote` (~120ms, <1 KB) and only rebuilds when `windows/` changes.
#>
param(
    [switch]$Force,
    [switch]$CheckOnly,
    [switch]$ForceRestart
)

$ErrorActionPreference = 'Stop'

$repoDir   = Split-Path -Parent $PSScriptRoot
$stateDir  = Join-Path $env:USERPROFILE '.local\state\pixel-updater'
$stateFile = Join-Path $stateDir 'state.json'
$logFile   = Join-Path $stateDir 'update.log'
$branch    = 'main'

New-Item -ItemType Directory -Force -Path $stateDir | Out-Null

# Rotate log at 512 KB
if ((Test-Path $logFile) -and ((Get-Item $logFile).Length -gt 524288)) {
    Move-Item -Force $logFile "$logFile.1" -ErrorAction SilentlyContinue
}

function Write-Log([string]$Message) {
    $ts = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
    $line = "[$ts] $Message"
    Add-Content -Path $logFile -Value $line -Encoding UTF8
}

function Read-State {
    if (Test-Path $stateFile) {
        try {
            return Get-Content -Path $stateFile -Raw -Encoding UTF8 | ConvertFrom-Json
        } catch {}
    }
    return $null
}

function Write-State(
    [string]$Status,
    [string]$CurrentSha,
    [string]$RemoteSha,
    [string]$DeployedSha,
    [bool]$PendingRestart,
    [string]$LastFailedSha,
    [string]$LastError,
    [string]$LastUpdatedUtc
) {
    $prev = Read-State
    $updatedVal = if ($LastUpdatedUtc) { $LastUpdatedUtc } elseif ($prev -and $prev.last_updated_utc) { [string]$prev.last_updated_utc } else { '' }
    $deployedVal = if ($DeployedSha) { $DeployedSha } elseif ($prev -and $prev.deployed_sha) { [string]$prev.deployed_sha } else { '' }
    $obj = [ordered]@{
        status           = $Status
        current_sha      = $CurrentSha
        remote_sha       = $RemoteSha
        deployed_sha     = $deployedVal
        pending_restart  = $PendingRestart
        last_failed_sha  = $LastFailedSha
        last_error       = $LastError
        last_checked_utc = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
        last_updated_utc = $updatedVal
    }
    $tmp = "$stateFile.tmp"
    $obj | ConvertTo-Json -Depth 4 | Set-Content -Path $tmp -Encoding UTF8
    Move-Item -Force $tmp $stateFile
}

# Single-instance mutex (prevents overlapping scheduled runs)
$createdNew = $false
$mutex = New-Object System.Threading.Mutex($true, 'Local\PixelWin_Updater_v1', [ref]$createdNew)
if (-not $createdNew) {
    $mutex.Dispose()
    exit 0
}

try {
    Push-Location $repoDir
    try {
        $localSha = (& git rev-parse HEAD 2>$null | Out-String).Trim()
        if (-not $localSha) { throw "Failed to read git HEAD in $repoDir" }

        $prevState     = Read-State
        $pending       = [bool]($prevState -and $prevState.pending_restart -eq $true)
        $lastFailedSha = if ($prevState -and $prevState.last_failed_sha) { [string]$prevState.last_failed_sha } else { '' }
        $deployedSha   = if ($prevState -and $prevState.deployed_sha) { [string]$prevState.deployed_sha } else { $localSha }

        # Fast ~120ms remote SHA probe (zero pack transfer if unchanged)
        $lsOut = (& git ls-remote origin "refs/heads/$branch" 2>$null | Out-String).Trim()
        $remoteSha = if ($lsOut) { ($lsOut -split '\s+')[0] } else { '' }
        if (-not $remoteSha) {
            Write-Log "offline or git ls-remote failed (local=$($localSha.Substring(0,7)))"
            Write-State 'offline' $localSha '' $deployedSha $pending $lastFailedSha 'git ls-remote unreachable' ''
            exit 1
        }

        if ($CheckOnly) {
            if ($localSha -ne $remoteSha) {
                Write-Output "UPDATE_AVAILABLE $($localSha.Substring(0,7)) -> $($remoteSha.Substring(0,7))"
                exit 0
            } elseif ($pending) {
                Write-Output "PENDING_RESTART $($localSha.Substring(0,7))"
                exit 0
            } elseif ($lastFailedSha -and ($lastFailedSha -eq $localSha) -and ($deployedSha -ne $localSha)) {
                Write-Output "BUILD_FAILED $($localSha.Substring(0,7))"
                exit 0
            } else {
                Write-Output "UP_TO_DATE $($localSha.Substring(0,7))"
                exit 0
            }
        }

        if ($remoteSha -eq $lastFailedSha -and (-not $Force) -and (-not $pending)) {
            Write-Log "skipping previously failed commit $($remoteSha.Substring(0,7)) (pass -Force to retry)"
            exit 0
        }

        if ($localSha -eq $remoteSha -and ($deployedSha -eq $localSha) -and (-not $pending) -and (-not $Force)) {
            Write-State 'up_to_date' $localSha $remoteSha $deployedSha $false '' '' ''
            Write-Output "PixelWin is up to date ($($localSha.Substring(0,7)))."
            exit 0
        }

        $needsWinBuild = $false
        $baseSha = $deployedSha

        if ($localSha -ne $remoteSha) {
            $dirty = (& git status --porcelain 2>$null | Out-String).Trim()
            if ($dirty) {
                Write-Log "dirty working tree in $repoDir — skipping auto-update"
                Write-State 'dirty_skipped' $localSha $remoteSha $deployedSha $pending $lastFailedSha 'Local uncommitted changes present' ''
                Write-Output 'Skipped auto-update: local working tree has uncommitted changes.'
                exit 1
            }

            Write-Log "pulling origin/$branch ($($localSha.Substring(0,7)) -> $($remoteSha.Substring(0,7)))"
            & git fetch --quiet origin $branch 2>&1 | Out-Null
            if ($LASTEXITCODE -ne 0) {
                Write-Log "git fetch failed for $($remoteSha.Substring(0,7))"
                Write-State 'failed' $localSha $remoteSha $deployedSha $pending $remoteSha 'git fetch failed' ''
                exit 1
            }
            & git pull --ff-only --quiet origin $branch 2>&1 | Out-Null
            if ($LASTEXITCODE -ne 0) {
                Write-Log "git pull --ff-only failed for $($remoteSha.Substring(0,7))"
                Write-State 'failed' $localSha $remoteSha $deployedSha $pending $remoteSha 'git pull --ff-only failed' ''
                exit 1
            }

            $localSha = (& git rev-parse HEAD 2>$null | Out-String).Trim()
        }

        if ($baseSha -ne $localSha) {
            & git cat-file -e "${baseSha}^{commit}" 2>$null
            if ($LASTEXITCODE -eq 0) {
                $changed = & git diff --name-only $baseSha $localSha 2>$null
                if ($changed | Where-Object { $_ -match '^windows/' }) {
                    $needsWinBuild = $true
                }
            } else {
                $needsWinBuild = $true
            }
        }

        if ($pending -or $Force) {
            $needsWinBuild = $true
        }

        if (-not $needsWinBuild) {
            $nowUtc = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
            Write-Log "pulled $($localSha.Substring(0,7)) (no Windows changes — skipped rebuild)"
            Write-State 'up_to_date' $localSha $remoteSha $localSha $false '' '' $nowUtc
            Write-Output "Updated repo to $($localSha.Substring(0,7)) (no Windows rebuild needed)."
            exit 0
        }

        $buildScript = Join-Path $PSScriptRoot 'build.ps1'

        # Never interrupt an active scrcpy mirror session unless -ForceRestart is specified
        $scrcpyRunning = $null -ne (Get-Process -Name 'scrcpy' -ErrorAction SilentlyContinue)
        if ((-not $ForceRestart) -and $scrcpyRunning) {
            Write-Log "scrcpy is active — staging build for $($localSha.Substring(0,7)) and deferring restart"
            try {
                & $buildScript -StageOnly *>> $logFile
                Write-State 'deferred_mirror_active' $localSha $remoteSha $deployedSha $true '' "Staged $($localSha.Substring(0,7)); waiting for mirror window to close" ''
                Write-Output "Update $($localSha.Substring(0,7)) staged (deferred while scrcpy is active)."
                exit 0
            }
            catch {
                Write-Log "staged build failed for $($localSha.Substring(0,7)): $($_.Exception.Message)"
                Write-State 'failed' $localSha $remoteSha $deployedSha $false $localSha "dotnet publish staged build failed (see update.log)" ''
                exit 1
            }
        }

        Write-Log "building & deploying PixelWin for $($localSha.Substring(0,7))..."
        try {
            & $buildScript -RestartTray *>> $logFile
        }
        catch {
            Write-Log "build.ps1 failed for $($localSha.Substring(0,7)): $($_.Exception.Message)"
            Write-State 'failed' $localSha $remoteSha $deployedSha $false $localSha "PixelWin build failed (see update.log)" ''
            exit 1
        }

        $nowUtc = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
        Write-State 'updated' $localSha $remoteSha $localSha $false '' '' $nowUtc
        Write-Log "deployed PixelWin @ $($localSha.Substring(0,7))"
        Write-Output "Updated PixelWin to $($localSha.Substring(0,7))."
    }
    finally {
        Pop-Location
    }
}
finally {
    try { $mutex.ReleaseMutex() } catch {}
    $mutex.Dispose()
}
