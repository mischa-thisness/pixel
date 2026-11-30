@echo off
setlocal
if exist "%LOCALAPPDATA%\Microsoft\WinGet\Links\adb.exe" (
    "%LOCALAPPDATA%\Microsoft\WinGet\Links\adb.exe" %*
    exit /b %ERRORLEVEL%
)
for /d %%D in ("%LOCALAPPDATA%\Microsoft\WinGet\Packages\Google.PlatformTools*") do (
    if exist "%%~D\platform-tools\adb.exe" (
        "%%~D\platform-tools\adb.exe" %*
        exit /b %ERRORLEVEL%
    )
)
adb.exe %*
