@echo off
rem One click: Nova desktop icon + Start Menu + autostart.
cd /d "%~dp0"
py -3 install_nova.py %*
if errorlevel 1 python install_nova.py %*
echo.
pause
