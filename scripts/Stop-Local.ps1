. (Join-Path $PSScriptRoot 'Local-Runtime.ps1')
if (Test-LocalGuiRunning) { throw 'Close the parking interface window before stopping its database.' }
$taskSettings = Read-LocalSettings
if (-not (Get-NetTCPConnection -LocalPort $taskSettings.Port -State Listen -ErrorAction SilentlyContinue)) { Write-Output 'Project database is already stopped.'; exit 0 }
$taskServerId = Assert-LocalServerOwner $taskSettings
$taskProcess = Get-Process -Id $taskServerId
Invoke-LocalDatabaseHelper 'shutdown' $taskSettings
if (-not $taskProcess.WaitForExit(10000)) { throw 'Database shutdown is still completing. Do not restart it yet.' }
Write-Output 'Project database stopped. All local data has been retained.'
