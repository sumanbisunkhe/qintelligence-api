@echo off
REM ===========================================================================
REM  DEPRECATED - do not use.
REM
REM  Companion to register_button_handler.bat, which itself is deprecated in
REM  favour of cc4_watcher.py (ControlCenter4 folder watcher). Kept only for
REM  reference / rollback of the old STI registry binding.
REM ===========================================================================
setlocal
cd /d "%~dp0"

REM Re-launch elevated (as Administrator) if we are not already.
net session >nul 2>&1
if %errorlevel% neq 0 (
  echo This needs Administrator rights to remove the HKLM scanner-event binding.
  echo Requesting elevation...
  powershell -NoProfile -Command "Start-Process -Verb RunAs -FilePath '%~f0'"
  exit /b
)

set "PY="
if exist ".venv32\Scripts\python.exe"  set "PY=.venv32\Scripts\python.exe"
if not defined PY if exist ".venv\Scripts\python.exe" set "PY=.venv\Scripts\python.exe"
if not defined PY set "PY=py"

"%PY%" register_button_handler.py --unregister %*
if errorlevel 1 (
  echo Removing the binding failed. See messages above.
  pause
  exit /b 1
)
echo.
echo Unregistered. The scanner Scan button goes back to its previous/Windows behaviour.
echo The backup at scanner-events-backup.reg can restore prior values if needed.
pause
