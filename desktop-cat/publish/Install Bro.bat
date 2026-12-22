@echo off
rem One click: Bro desktop icon + Start Menu + autostart.
cd /d "%~dp0"
py -3 install_bro.py %*
if errorlevel 1 python install_bro.py %*
echo.
pause
