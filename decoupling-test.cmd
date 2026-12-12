@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\Test-Decoupling.ps1" %*
exit /b %errorlevel%
