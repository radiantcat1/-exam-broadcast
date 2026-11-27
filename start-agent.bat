@echo off
chcp 65001 >nul
cd /d "%~dp0"

set "PS=%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe"
if not exist "%PS%" (
  echo [ERROR] Windows PowerShell not found: %PS%
  pause
  exit /b 1
)

"%PS%" -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-agent.ps1"

if errorlevel 1 (
  echo.
  echo [ERROR] Launcher failed. Read the message above.
  pause
)
