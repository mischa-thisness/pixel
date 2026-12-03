#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Zero-exposure, rollback-safe auto-updater for Windows 11 PixelWin.
    Follows the release branch ('stable', fast-forwarded by CI only after every job passed on main),
    health-checks the restarted tray and restores the previous PixelWin.exe if it does not come up.
    Fast-paths via `git ls-remote` (~120ms, <1 KB) and only rebuilds when `windows/` changes.
#>
param(
    [switch]$Force,
    [switch]$CheckOnly,
    [switch]$ForceRestart
)

$ErrorActionPreference = 'Stop'
# The scheduled task and the apps run this with Windows PowerShell 5.1 (powershell.exe): keep this file ASCII-only,
# because 5.1 reads a BOM-less script as ANSI, and run native commands that may write to stderr through
# Invoke-NativeQuiet or Invoke-GitLogged, because under 'Stop' 5.1 turns a redirected stderr line into a
# terminating error that would skip the offline / failed state below.
# Test-PixelTrayRunning / Stop-PixelTray: the tray only, never `PixelWin.exe --mcp` servers or CLI calls.
. (Join-Path $PSScriptRoot 'tray-process.ps1')

$repoDir   = Split-Path -Parent $PSScriptRoot
$stateDir  = Join-Path $env:USERPROFILE '.local\state\pixel-updater'
$stateFile = Join-Path $stateDir 'state.json'
$logFile   = Join-Path $stateDir 'update.log'
# Release branch to deploy. PIXEL_UPDATE_BRANCH=main follows every push again (not recommended).
$branch    = if ($env:PIXEL_UPDATE_BRANCH) { $env:PIXEL_UPDATE_BRANCH } else { 'stable' }
$fallbackBranch = 'main'
# Local branches the checkout may be on while it is updated (fast-forwarded to the release commit).
$deployBranches = @($branch, $fallbackBranch)
# Signed release tags: when this file (kept outside the repo) exists, only the newest vX.Y.Z tag whose
# SSH signature verifies against it is deployed, instead of the release branch. See README.
$allowedSigners = if ($env:PIXEL_UPDATE_ALLOWED_SIGNERS) { $env:PIXEL_UPDATE_ALLOWED_SIGNERS } else { Join-Path $env:USERPROFILE '.config\pixel\allowed_signers' }
$publishDir = Join-Path $PSScriptRoot 'PixelWin\publish'
$liveExe    = Join-Path $publishDir 'PixelWin.exe'
$backupExe  = Join-Path $publishDir 'PixelWin.exe.bak'

New-Item -ItemType Directory -Force -Path $stateDir | Out-Null

# Rotate log at 512 KB
if ((Test-Path $logFile) -and ((Get-Item $logFile).Length -gt 524288)) {
    Move-Item -Force $logFile "$logFile.1" -ErrorAction SilentlyContinue
}

# Everything appended to update.log is UTF-8: build output goes through Out-File -Encoding utf8, because in
# Windows PowerShell 5.1 `*>> $logFile` appends UTF-16LE between Write-Log's UTF-8 lines.
function Write-Log([string]$Message) {
    $ts = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture)
    $line = "[$ts] $Message"
    Add-Content -Path $logFile -Value $line -Encoding UTF8
}

# Runs a native command (redirect its stderr inside the block) under 'Continue' and returns its stdout lines;
# $LASTEXITCODE is set as usual.
function Invoke-NativeQuiet([scriptblock]$Command) {
    $ErrorActionPreference = 'Continue'
    & $Command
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
    [string]$LastUpdatedUtc,
    # Commit whose build was just staged in PixelWin\publish_stage (kept while a deferred restart is pending).
    [string]$StagedSha = ''
) {
    $prev = Read-State
    $updatedVal = if ($LastUpdatedUtc) { $LastUpdatedUtc } elseif ($prev -and $prev.last_updated_utc) { [string]$prev.last_updated_utc } else { '' }
    $deployedVal = if ($DeployedSha) { $DeployedSha } elseif ($prev -and $prev.deployed_sha) { [string]$prev.deployed_sha } else { '' }
    $stagedVal = if (-not $PendingRestart) { '' } elseif ($StagedSha) { $StagedSha } elseif ($prev -and $prev.staged_sha) { [string]$prev.staged_sha } else { '' }
    $obj = [ordered]@{
        status           = $Status
        current_sha      = $CurrentSha
        remote_sha       = $RemoteSha
        deployed_sha     = $deployedVal
        pending_restart  = $PendingRestart
        staged_sha       = $stagedVal
        last_failed_sha  = $LastFailedSha
        last_error       = $LastError
        last_checked_utc = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture)
        last_updated_utc = $updatedVal
    }
    $tmp = "$stateFile.tmp"
    $obj | ConvertTo-Json -Depth 4 | Set-Content -Path $tmp -Encoding UTF8
    Move-Item -Force $tmp $stateFile
}

function Start-PixelTray {
    if (-not (Invoke-PixelTrayTask '/Run')) {
        Start-Process -FilePath $liveExe -ArgumentList '--tray' -WindowStyle Hidden
    }
}

# Healthy = the restarted tray answers `PixelWin.exe status --json` over its named pipe with
# tray_running=true and is still alive a few seconds later (a staged exe that exists is not enough).
function Test-TrayHealthy([int]$TimeoutSec = 30) {
    if ($env:PIXEL_UPDATE_HEALTH_TIMEOUT) { $TimeoutSec = [int]$env:PIXEL_UPDATE_HEALTH_TIMEOUT }
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSec)
    while ([DateTime]::UtcNow -lt $deadline) {
        if (Test-PixelTrayRunning) {
            try {
                $json = (& $liveExe status --json 2>$null | Out-String)
                $st = $json | ConvertFrom-Json
                if ($st -and $st.tray_running -eq $true) {
                    Start-Sleep -Seconds 3
                    if (Test-PixelTrayRunning) { return $true }
                }
            } catch {}
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

# Single-instance mutex (prevents overlapping scheduled runs)
$createdNew = $false
$mutex = New-Object System.Threading.Mutex($true, 'Local\PixelWin_Updater_v1', [ref]$createdNew)
if (-not $createdNew) {
    # A scheduled run already holds the mutex. An explicit -Force run (install-autoupdate.ps1, a retry of a failed
    # build) waits for it instead of exiting as if it had updated.
    $acquired = $false
    if ($Force) {
        Write-Output 'Waiting for another update run to finish...'
        try { $acquired = $mutex.WaitOne([TimeSpan]::FromMinutes(10)) }
        catch [System.Threading.AbandonedMutexException] { $acquired = $true }
    }
    if (-not $acquired) {
        $mutex.Dispose()
        if ($Force) {
            Write-Output 'Another update run still holds the updater mutex; try again later.'
            exit 1
        }
        exit 0
    }
}

try {
    Push-Location $repoDir
    try {
        $localSha = (Invoke-NativeQuiet { & git rev-parse HEAD 2>$null } | Out-String).Trim()
        if (-not $localSha) { throw "Failed to read git HEAD in $repoDir" }

        $prevState     = Read-State
        $pending       = [bool]($prevState -and $prevState.pending_restart -eq $true)
        $lastFailedSha = if ($prevState -and $prevState.last_failed_sha) { [string]$prevState.last_failed_sha } else { '' }
        # Commit of the exe last installed by this updater. Empty without a state file (first run): nothing is known
        # to be installed, so the checkout is built instead of being recorded as deployed.
        $deployedSha   = if ($prevState -and $prevState.deployed_sha) { [string]$prevState.deployed_sha } else { '' }
        # Commit of the build a deferred update left staged in PixelWin\publish_stage ('' when none).
        $stagedSha     = if ($prevState -and $prevState.staged_sha) { [string]$prevState.staged_sha } else { '' }

        # Runs git with stderr captured into the log (native stderr would be a terminating error under
        # 'Stop' in Windows PowerShell 5.1) and returns its exit code.
        function Invoke-GitLogged([string[]]$GitArgs) {
            $old = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            try {
                & git @GitArgs 2>&1 | ForEach-Object { Add-Content -Path $logFile -Value ([string]$_) -Encoding UTF8 }
                return $LASTEXITCODE
            } finally {
                $ErrorActionPreference = $old
            }
        }

        # Why the allowed-signers file cannot be trusted, or '': it must be a regular file outside the
        # checkout, where a pushed commit could otherwise replace it.
        function Get-SignersProblem {
            $item = Get-Item -LiteralPath $allowedSigners -Force -ErrorAction SilentlyContinue
            if (-not $item -or $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
                return "$allowedSigners is not a regular file"
            }
            $repoFull = [IO.Path]::GetFullPath($repoDir).TrimEnd('\') + '\'
            if ($item.FullName.StartsWith($repoFull, [StringComparison]::OrdinalIgnoreCase)) {
                return "$allowedSigners is inside the repository"
            }
            return ''
        }

        # Fetches the release tag and returns why it must not be deployed, or '' when its SSH signature
        # verifies against the allowed-signers file and it points at the advertised commit.
        function Get-ReleaseTagProblem {
            if ((Invoke-GitLogged @('fetch', '--quiet', '--no-tags', 'origin', "+refs/tags/${releaseTag}:refs/tags/${releaseTag}")) -ne 0) {
                return "could not fetch tag $releaseTag"
            }
            $obj = ''
            try { $obj = (& git cat-file tag "refs/tags/$releaseTag" 2>$null | Out-String) } catch {}
            $objLines = @($obj -split "`r?`n")
            # git verifies the first signature block it finds (PGP, X.509 or SSH), so require that block to be
            # the SSH one: otherwise a GPG-signed tag would be checked against the gpg keyring, not allowed_signers.
            $firstSig = $objLines | Where-Object { $_.StartsWith('-----BEGIN ') } | Select-Object -First 1
            if ($firstSig -ne '-----BEGIN SSH SIGNATURE-----') {
                return "tag $releaseTag is not an SSH-signed annotated tag"
            }
            # The signed object must carry this tag name, so a tag signed for something else (or an older
            # release) cannot be re-published under a newer vX.Y.Z name.
            $headerEnd = [Array]::IndexOf($objLines, '')
            $header = if ($headerEnd -ge 0) { $objLines[0..$headerEnd] } else { $objLines }
            $tagLine = $header | Where-Object { $_.StartsWith('tag ') } | Select-Object -First 1
            if ($tagLine -ne "tag $releaseTag") {
                return "tag $releaseTag was signed under a different tag name"
            }
            $signersArg = 'gpg.ssh.allowedSignersFile=' + ($allowedSigners -replace '\\', '/')
            if ((Invoke-GitLogged @('-c', $signersArg, 'verify-tag', "refs/tags/$releaseTag")) -ne 0) {
                return "signature on tag $releaseTag does not verify against $allowedSigners"
            }
            $commit = ''
            try { $commit = (& git rev-parse --verify --quiet "refs/tags/$releaseTag^{commit}" 2>$null | Out-String).Trim() } catch {}
            if ($commit -ne $remoteSha) {
                $short = if ($commit.Length -ge 7) { $commit.Substring(0,7) } else { $commit }
                return "tag $releaseTag points at $short, not the advertised $($remoteSha.Substring(0,7))"
            }
            return ''
        }

        function Exit-Unverified([string]$Reason) {
            Write-Log "not deploying: $Reason"
            Write-State 'failed' $localSha $remoteSha $deployedSha $pending $lastFailedSha $Reason ''
            Write-Output "Refused auto-update: $Reason."
            exit 1
        }

        $signedMode = $false
        $releaseTag = ''
        $remoteSha = ''
        if (Test-Path -LiteralPath $allowedSigners) {
            $signedMode = $true
            $problem = Get-SignersProblem
            if ($problem) { Exit-Unverified $problem }
        } elseif ($env:PIXEL_UPDATE_REQUIRE_SIGNED -eq '1') {
            Exit-Unverified "PIXEL_UPDATE_REQUIRE_SIGNED=1 but $allowedSigners does not exist"
        }

        if ($signedMode) {
            $lsLines = @(Invoke-NativeQuiet { & git ls-remote --tags origin 'refs/tags/v*' 2>$null })
            $lsOk = ($LASTEXITCODE -eq 0)
            if (-not $lsOk) {
                Write-Log "offline or git ls-remote failed (local=$($localSha.Substring(0,7)))"
                Write-State 'offline' $localSha '' $deployedSha $pending $lastFailedSha 'git ls-remote unreachable' ''
                exit 1
            }
            # Newest vMAJOR[.MINOR[.PATCH[.BUILD]]] tag and the commit it points at (peeled ^{} line if annotated).
            $direct = @{}
            $peeled = @{}
            foreach ($l in $lsLines) {
                $cols = ([string]$l).Trim() -split '\s+'
                if ($cols.Count -ne 2) { continue }
                $m = [regex]::Match($cols[1], '^refs/tags/(v[0-9]+(?:\.[0-9]+){0,3})(\^\{\})?$')
                if (-not $m.Success) { continue }
                if ($m.Groups[2].Success) { $peeled[$m.Groups[1].Value] = $cols[0] } else { $direct[$m.Groups[1].Value] = $cols[0] }
            }
            $bestKey = $null
            foreach ($name in $direct.Keys) {
                $key = $null
                try {
                    $parts = @($name.Substring(1).Split('.') | ForEach-Object { [int]$_ })
                    while ($parts.Count -lt 4) { $parts += 0 }
                    $key = [version]::new($parts[0], $parts[1], $parts[2], $parts[3])
                } catch { continue }
                if ($null -eq $bestKey -or $key -gt $bestKey) { $bestKey = $key; $releaseTag = $name }
            }
            if (-not $releaseTag) { Exit-Unverified 'no vX.Y.Z release tag on origin' }
            $remoteSha = if ($peeled.ContainsKey($releaseTag)) { [string]$peeled[$releaseTag] } else { [string]$direct[$releaseTag] }
            $releaseLabel = "tag $releaseTag"
        } else {
            # Fast ~120ms remote SHA probe (zero pack transfer if unchanged)
            $lsLines = @(Invoke-NativeQuiet { & git ls-remote origin "refs/heads/$branch" "refs/heads/$fallbackBranch" 2>$null })
            if (-not ($lsLines | Where-Object { $_ })) {
                Write-Log "offline or git ls-remote failed (local=$($localSha.Substring(0,7)))"
                Write-State 'offline' $localSha '' $deployedSha $pending $lastFailedSha 'git ls-remote unreachable' ''
                exit 1
            }
            $refShas = @{}
            foreach ($l in $lsLines) {
                $cols = ([string]$l).Trim() -split '\s+'
                if ($cols.Count -ge 2) { $refShas[$cols[1]] = $cols[0] }
            }
            $remoteSha = [string]$refShas["refs/heads/$branch"]
            if (-not $remoteSha) {
                # Upgrade path: until CI has promoted a first green commit to the release branch, keep following main.
                Write-Log "release branch '$branch' not found on origin; following '$fallbackBranch' until CI creates it"
                $branch = $fallbackBranch
                $remoteSha = [string]$refShas["refs/heads/$branch"]
            }
            if (-not $remoteSha) {
                Write-Log "no '$branch' branch on origin (local=$($localSha.Substring(0,7)))"
                Write-State 'failed' $localSha '' $deployedSha $pending $lastFailedSha 'release branch not found on origin' ''
                exit 1
            }
            $releaseLabel = "origin/$branch"
        }

        # Only the release commit itself is deployed: never a feature branch, a detached HEAD, uncommitted
        # edits or local commits that are not on the release ref. Returns the reason, or '' when it may.
        function Get-DeployBlocker {
            # Native stderr can surface as a terminating error under 'Stop' in Windows PowerShell 5.1.
            $cur = ''
            try { $cur = (& git symbolic-ref --quiet --short HEAD 2>$null | Out-String).Trim() } catch {}
            if (-not $cur) {
                return "checkout is not on a branch (detached HEAD); switch to $($deployBranches[0]) or $fallbackBranch"
            }
            if ($deployBranches -notcontains $cur) {
                return "checkout is on branch '$cur', not $($deployBranches[0]) or $fallbackBranch"
            }
            if ($localSha -ne $remoteSha) {
                $haveRemote = $false
                $isAncestor = $false
                try {
                    & git cat-file -e "${remoteSha}^{commit}" 2>$null
                    $haveRemote = ($LASTEXITCODE -eq 0)
                    if ($haveRemote) {
                        & git merge-base --is-ancestor $localSha $remoteSha 2>$null
                        $isAncestor = ($LASTEXITCODE -eq 0)
                    }
                } catch {}
                if ($haveRemote -and -not $isAncestor) {
                    return "local HEAD $($localSha.Substring(0,7)) has commits that are not on $releaseLabel ($($remoteSha.Substring(0,7)))"
                }
            }
            return ''
        }

        function Exit-BranchSkipped([string]$Reason) {
            Write-Log "not deploying: $Reason"
            Write-State 'branch_skipped' $localSha $remoteSha $deployedSha $pending $lastFailedSha $Reason ''
            Write-Output "Skipped auto-update: $Reason."
            exit 1
        }

        if ($CheckOnly) {
            $blocker = Get-DeployBlocker
            if ($blocker) {
                Write-Output "BRANCH_SKIPPED $($localSha.Substring(0,7)) ($blocker)"
                exit 0
            } elseif ($localSha -ne $remoteSha) {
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

        # Protect local uncommitted work, and never build it (also not when HEAD already is the release commit)
        $dirty = (Invoke-NativeQuiet { & git status --porcelain 2>$null } | Out-String).Trim()
        if ($dirty) {
            Write-Log "dirty working tree in $repoDir - skipping auto-update"
            Write-State 'dirty_skipped' $localSha $remoteSha $deployedSha $pending $lastFailedSha 'Local uncommitted changes present' ''
            Write-Output 'Skipped auto-update: local working tree has uncommitted changes.'
            exit 1
        }
        $blocker = Get-DeployBlocker
        if ($blocker) { Exit-BranchSkipped $blocker }

        # Signed mode: verify the tag even when HEAD already is its commit (it may have arrived by a manual pull).
        if ($signedMode) {
            $problem = Get-ReleaseTagProblem
            if ($problem) { Exit-Unverified $problem }
            Write-Log "verified signed release tag $releaseTag ($($remoteSha.Substring(0,7)))"
        }

        if ($localSha -ne $remoteSha) {
            Write-Log "fetching $releaseLabel ($($localSha.Substring(0,7)) -> $($remoteSha.Substring(0,7)))"
            $fetchRc = 0
            if (-not $signedMode) {
                $fetchRc = Invoke-GitLogged @('fetch', '--quiet', '--no-tags', 'origin', "+refs/heads/${branch}:refs/remotes/origin/${branch}")
            }
            if ($fetchRc -ne 0) {
                Write-Log "git fetch failed for $($remoteSha.Substring(0,7))"
                Write-State 'failed' $localSha $remoteSha $deployedSha $pending $lastFailedSha 'git fetch failed' ''
                exit 1
            }
            # Re-check now that the release commit is present locally (local commits not on the release ref).
            $blocker = Get-DeployBlocker
            if ($blocker) { Exit-BranchSkipped $blocker }
            if ((Invoke-GitLogged @('merge', '--ff-only', '--quiet', $remoteSha)) -ne 0) {
                Write-Log "fast-forward to $($remoteSha.Substring(0,7)) failed"
                Write-State 'failed' $localSha $remoteSha $deployedSha $pending $remoteSha 'git merge --ff-only failed' ''
                exit 1
            }

            $localSha = (Invoke-NativeQuiet { & git rev-parse HEAD 2>$null } | Out-String).Trim()
            if ($localSha -ne $remoteSha) {
                Write-Log "HEAD $($localSha.Substring(0,7)) is not the release commit $($remoteSha.Substring(0,7)) after fast-forward"
                Write-State 'failed' $localSha $remoteSha $deployedSha $pending $remoteSha 'checkout did not land on the release commit' ''
                exit 1
            }
        }

        if ($baseSha -ne $localSha) {
            Invoke-NativeQuiet { & git cat-file -e "${baseSha}^{commit}" 2>$null } | Out-Null
            if ($LASTEXITCODE -eq 0) {
                $changed = Invoke-NativeQuiet { & git diff --name-only $baseSha $localSha 2>$null }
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
            $nowUtc = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture)
            Write-Log "pulled $($localSha.Substring(0,7)) (no Windows changes - skipped rebuild)"
            Write-State 'up_to_date' $localSha $remoteSha $localSha $false '' '' $nowUtc
            Write-Output "Updated repo to $($localSha.Substring(0,7)) (no Windows rebuild needed)."
            exit 0
        }

        $buildScript = Join-Path $PSScriptRoot 'build.ps1'

        # A deferred update whose build is already staged for this exact commit is not published again: while
        # the mirror stays open each run only re-checks it, and once it closes the staged exe itself is deployed.
        $stagedExe = Join-Path $PSScriptRoot 'PixelWin\publish_stage\PixelWin.exe'
        $reuseStaged = $pending -and (-not $Force) -and ($stagedSha -ne '') -and ($stagedSha -eq $localSha) -and (Test-Path $stagedExe)

        # Never interrupt an active scrcpy mirror session unless -ForceRestart is specified
        $scrcpyRunning = $null -ne (Get-Process -Name 'scrcpy' -ErrorAction SilentlyContinue)
        if ((-not $ForceRestart) -and $scrcpyRunning) {
            if ($reuseStaged) {
                Write-State 'deferred_mirror_active' $localSha $remoteSha $deployedSha $true '' "Staged $($localSha.Substring(0,7)); waiting for mirror window to close" ''
                Write-Output "Update $($localSha.Substring(0,7)) already staged (deferred while scrcpy is active)."
                exit 0
            }
            Write-Log "scrcpy is active - staging build for $($localSha.Substring(0,7)) and deferring restart"
            try {
                & $buildScript -StageOnly *>&1 | Out-File -FilePath $logFile -Append -Encoding utf8
                Write-State 'deferred_mirror_active' $localSha $remoteSha $deployedSha $true '' "Staged $($localSha.Substring(0,7)); waiting for mirror window to close" '' $localSha
                Write-Output "Update $($localSha.Substring(0,7)) staged (deferred while scrcpy is active)."
                exit 0
            }
            catch {
                Write-Log "staged build failed for $($localSha.Substring(0,7)): $($_.Exception.Message)"
                Write-State 'failed' $localSha $remoteSha $deployedSha $false $localSha "dotnet publish staged build failed (see update.log)" ''
                exit 1
            }
        }

        if ($reuseStaged) {
            Write-Log "deploying the PixelWin staged for $($localSha.Substring(0,7))..."
            try {
                & $buildScript -DeployStaged -RestartTray -KeepBackup *>&1 | Out-File -FilePath $logFile -Append -Encoding utf8
            }
            catch {
                Write-Log "staged build for $($localSha.Substring(0,7)) could not be deployed ($($_.Exception.Message)); rebuilding"
                $reuseStaged = $false
            }
        }
        if (-not $reuseStaged) {
            Write-Log "building & deploying PixelWin for $($localSha.Substring(0,7))..."
            try {
                & $buildScript -RestartTray -KeepBackup *>&1 | Out-File -FilePath $logFile -Append -Encoding utf8
            }
            catch {
                Write-Log "build.ps1 failed for $($localSha.Substring(0,7)): $($_.Exception.Message)"
                Write-State 'failed' $localSha $remoteSha $deployedSha $false $localSha "PixelWin build failed (see update.log)" ''
                exit 1
            }
        }

        if (-not (Test-TrayHealthy)) {
            Write-Log "health check failed for $($localSha.Substring(0,7)) (tray not answering); restoring previous PixelWin.exe"
            [void](Invoke-PixelTrayTask '/End')
            Stop-PixelTray
            Start-Sleep -Milliseconds 450
            if (Test-Path $backupExe) {
                # The failed exe may still be held by an MCP stdio server started from it; rename it out of the way.
                [void](Move-PixelExeAside $liveExe (Join-Path $publishDir 'PixelWin.exe.failed'))
                Copy-Item -Path $backupExe -Destination $liveExe -Force -ErrorAction SilentlyContinue
                Remove-Item -Force $backupExe -ErrorAction SilentlyContinue
                Start-PixelTray
            }
            Write-State 'failed' $localSha $remoteSha $deployedSha $false $localSha "PixelWin did not start after update; previous build restored (see update.log)" ''
            exit 1
        }
        if (Test-Path $backupExe) {
            Remove-Item -Force $backupExe -ErrorAction SilentlyContinue
        }

        $nowUtc = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture)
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
