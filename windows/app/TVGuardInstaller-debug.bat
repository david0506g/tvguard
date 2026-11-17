@echo off
cd /d "%~dp0"
set ELECTRON_ENABLE_LOGGING=1
echo Logs: %APPDATA%\TVGuardInstaller\installer.log
echo Chrome: %APPDATA%\TVGuardInstaller\chrome.log
echo.
echo Starting with GPU disabled and sandbox disabled for diagnosis...
"TVGuardInstaller.exe" --enable-logging --disable-gpu --no-sandbox
echo.
echo Exit code: %ERRORLEVEL%
echo.
echo ---- installer.log ----
if exist "%APPDATA%\TVGuardInstaller\installer.log" type "%APPDATA%\TVGuardInstaller\installer.log"
echo.
echo ---- chrome.log ----
if exist "%APPDATA%\TVGuardInstaller\chrome.log" type "%APPDATA%\TVGuardInstaller\chrome.log"
pause
