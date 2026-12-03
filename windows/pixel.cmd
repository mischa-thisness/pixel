@echo off
rem Console front end for PixelWin.exe, which is a GUI-subsystem program: cmd.exe and PowerShell
rem neither wait for it nor receive its exit code when its output goes to the console. This shim
rem waits for each CLI command and passes its exit code on, so `pixel status` behaves like a normal
rem console command (prompt returns after the output, %ERRORLEVEL% / $LASTEXITCODE are set).
rem build.ps1 copies it next to PixelWin.exe; put that folder on PATH to type `pixel <command>`.
setlocal
set "PIXELWIN=%~dp0PixelWin.exe"
if not exist "%PIXELWIN%" (
    echo ERROR: PixelWin.exe not found next to %~nx0 1>&2
    exit /b 1
)

rem Starting the tray (no arguments, --tray / --minimized / --background, or `toggle` while no tray is
rem running) must not block this console until the tray quits.
set "WAIT=1"
set "FIRST=%~1"
if "%FIRST%"=="" set "WAIT=0"
if /i "%FIRST%"=="--tray" set "WAIT=0"
if /i "%FIRST%"=="--minimized" set "WAIT=0"
if /i "%FIRST%"=="--background" set "WAIT=0"
if /i "%FIRST%"=="toggle" set "WAIT=0"
if /i "%FIRST%"=="--toggle" set "WAIT=0"

rem The tray keeps running, so it writes to nul rather than to this console's (possibly redirected) streams.
if "%WAIT%"=="0" start "" "%PIXELWIN%" %* <nul >nul 2>&1
if "%WAIT%"=="0" exit /b 0
start "" /b /wait "%PIXELWIN%" %*
exit /b %ERRORLEVEL%
