@echo off
setlocal
set "ADB_BIN="
if exist "%LOCALAPPDATA%\Microsoft\WinGet\Links\adb.exe" set "ADB_BIN=%LOCALAPPDATA%\Microsoft\WinGet\Links\adb.exe"
if not defined ADB_BIN (
    for /d %%D in ("%LOCALAPPDATA%\Microsoft\WinGet\Packages\Google.PlatformTools*") do (
        if exist "%%~D\platform-tools\adb.exe" set "ADB_BIN=%%~D\platform-tools\adb.exe"
    )
)
if defined ADB_BIN set "ADB=%ADB_BIN%"

if exist "%LOCALAPPDATA%\Microsoft\WinGet\Links\scrcpy.exe" (
    "%LOCALAPPDATA%\Microsoft\WinGet\Links\scrcpy.exe" %*
    exit /b %ERRORLEVEL%
)
for /d %%D in ("%LOCALAPPDATA%\Microsoft\WinGet\Packages\Genymobile.scrcpy*") do (
    for /r "%%~D" %%F in (scrcpy.exe) do (
        "%%~F" %*
        exit /b %ERRORLEVEL%
    )
)
scrcpy.exe %*
