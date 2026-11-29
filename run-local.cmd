@echo off
setlocal
set "PSModulePath=%SystemRoot%\System32\WindowsPowerShell\v1.0\Modules"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\Start-Local.ps1" %*
if errorlevel 1 goto failed
exit /b 0
:failed
echo Local startup failed. See the message above and .local\logs.
pause
exit /b 1
