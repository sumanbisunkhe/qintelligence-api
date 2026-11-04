@echo off
REM ===========================================================================
REM  DEPRECATED - do not use.
REM
REM  This Windows Still Image (STI) registry binding was replaced by the
REM  ControlCenter4 folder watcher (cc4_watcher.py). Testing confirmed the
REM  Brother DCP-1510 driver handles the physical Start button internally via
REM  ControlCenter4 and never dispatches STI events, so the handler registered
REM  here is never launched. Kept only for reference / rollback.
REM
REM  Please use cc4_watcher.py instead (see README).
REM ===========================================================================
setlocal
cd /d "%~dp0"

REM Re-launch elevated (as Administrator) if we are not already.
net session >nul 2>&1
if %errorlevel% neq 0 (
  echo This needs Administrator rights to write the HKLM scanner-event binding.
  echo Requesting elevation...
  powershell -NoProfile -Command "Start-Process -Verb RunAs -FilePath '%~f0'"
  exit /b
)

REM Choose a Python interpreter to run the register script (only needs stdlib winreg).
set "PY="
if exist ".venv32\Scripts\python.exe"  set "PY=.venv32\Scripts\python.exe"
if not defined PY if exist ".venv\Scripts\python.exe" set "PY=.venv\Scripts\python.exe"
if not defined PY set "PY=py"

"%PY%" register_button_handler.py %*
if errorlevel 1 (
  echo.
  echo Binding failed. Messages above explain why (e.g. scanner not present).
  pause
  exit /b 1
)

echo.
echo NOTE: The STI service restart was removed. This whole approach is
echo deprecated - use cc4_watcher.py instead. See README.
pause
