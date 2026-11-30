# Required parameters:
# @raycast.schemaVersion 1
# @raycast.title PixelWin Control HUD
# @raycast.mode silent
# @raycast.icon 📱
# @raycast.packageName PixelWin

$candidates = @(
    $env:PIXEL_WIN_EXE,
    (Join-Path $PSScriptRoot '..\PixelWin\publish\PixelWin.exe'),
    (Join-Path $env:USERPROFILE 'Projects\pixel\windows\PixelWin\publish\PixelWin.exe')
) | Where-Object { $_ -and (Test-Path $_) }

$exe = $candidates | Select-Object -First 1
if (-not $exe) {
    Write-Error "PixelWin.exe not found. Set PIXEL_WIN_EXE or build windows\build.ps1 first."
    exit 1
}

& $exe toggle
