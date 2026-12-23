@echo off
chcp 65001 >nul
rem Query anonymous install/update counts (see telemetry-worker/). Double-click to run.
set "PY=%USERPROFILE%\.workbuddy\binaries\python\versions\3.13.12\python.exe"
if not exist "%PY%" set "PY=python"
"%PY%" "%~dp0telemetry_stats.py"
echo.
if not defined YR_NOPAUSE pause
