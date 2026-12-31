@echo off
cd /d "%~dp0"
python serve_apk.py
if errorlevel 1 py serve_apk.py
pause
