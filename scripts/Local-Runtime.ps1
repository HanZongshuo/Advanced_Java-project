$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Security\Microsoft.PowerShell.Security.psd1') -ErrorAction Stop
$taskProjectRoot = Split-Path $PSScriptRoot -Parent
$taskLocalRoot = Join-Path $taskProjectRoot '.local'
$taskSettingsFile = Join-Path $taskLocalRoot 'settings.json'

function New-LocalProtectedPassword {
    $taskBytes = New-Object byte[] 32
    $taskRandom = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $taskRandom.GetBytes($taskBytes) } finally { $taskRandom.Dispose() }
    $taskPlain = [Convert]::ToBase64String($taskBytes) + 'aA1!'
    return (ConvertTo-SecureString $taskPlain -AsPlainText -Force | ConvertFrom-SecureString)
}

function Get-LocalPassword([string]$Protected) {
    $taskSecure = ConvertTo-SecureString $Protected
    return ([Management.Automation.PSCredential]::new('local', $taskSecure)).GetNetworkCredential().Password
}

function Read-LocalSettings {
    if (-not (Test-Path -LiteralPath $taskSettingsFile)) { throw 'Local runtime has not been configured yet.' }
    return (Get-Content -LiteralPath $taskSettingsFile -Raw | ConvertFrom-Json)
}

function Test-LocalGuiRunning {
    $taskGuiFile = Join-Path $taskLocalRoot 'gui.pid'
    if (-not (Test-Path -LiteralPath $taskGuiFile)) { return $false }
    $taskGuiId = [int](Get-Content -LiteralPath $taskGuiFile)
    $taskGuiInfo = Get-CimInstance Win32_Process -Filter "ProcessId = $taskGuiId"
    return ($taskGuiInfo -and $taskGuiInfo.CommandLine -and
        $taskGuiInfo.CommandLine.IndexOf($taskProjectRoot, [StringComparison]::OrdinalIgnoreCase) -ge 0 -and
        $taskGuiInfo.CommandLine.Contains('org.example.Main'))
}

function Assert-LocalServerOwner($Settings) {
    $taskPidFile = Join-Path $taskLocalRoot 'mysql\server.pid'
    if (-not (Test-Path -LiteralPath $taskPidFile)) { throw 'Local MySQL process does not have its expected PID file.' }
    $taskServerId = [int](Get-Content -LiteralPath $taskPidFile)
    $taskProcess = Get-CimInstance Win32_Process -Filter "ProcessId = $taskServerId"
    $taskExpectedData = Join-Path $taskLocalRoot 'mysql\data'
    if (-not $taskProcess -or $taskProcess.CommandLine.IndexOf($taskExpectedData, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw 'The database port is not owned by this project runtime.'
    }
    return $taskServerId
}

function Invoke-LocalDatabaseHelper([string]$Mode, $Settings) {
    $taskJdbc = Join-Path $taskLocalRoot 'lib\mysql-connector-j-26.10.0.jar'
    $taskClassPath = (Join-Path $taskLocalRoot 'classes') + ';' + $taskJdbc
    $taskOldAdmin = $env:PARKING_LOCAL_ADMIN_PASSWORD
    $taskOldApp = $env:PARKING_LOCAL_APP_PASSWORD
    try {
        $env:PARKING_LOCAL_ADMIN_PASSWORD = Get-LocalPassword $Settings.AdminPassword
        $env:PARKING_LOCAL_APP_PASSWORD = Get-LocalPassword $Settings.AppPassword
        & java -cp $taskClassPath org.example.local.LocalDatabaseSetup $Mode $taskProjectRoot $Settings.Port
        if ($LASTEXITCODE -ne 0) { throw ('Local database ' + $Mode + ' failed. See the preceding error.') }
    } finally {
        $env:PARKING_LOCAL_ADMIN_PASSWORD = $taskOldAdmin
        $env:PARKING_LOCAL_APP_PASSWORD = $taskOldApp
    }
}
