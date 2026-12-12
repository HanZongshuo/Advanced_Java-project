$ErrorActionPreference = 'Stop'
$taskSettlementRoot = Split-Path $PSScriptRoot -Parent
$taskSettlementTarget = if ($env:PARKING_TEST_TARGET) { [IO.Path]::GetFullPath($env:PARKING_TEST_TARGET) } else { Join-Path $taskSettlementRoot 'target' }
if ((Split-Path $taskSettlementTarget -Leaf) -ne 'target') { throw 'PARKING_TEST_TARGET must name a target directory.' }
$taskPeerRuntime = Join-Path (Split-Path $taskSettlementRoot -Parent) 'Advanced_Java-project\.local'

function Find-SettlementFile([string[]]$Candidates, [string]$Description) {
    foreach ($taskCandidate in $Candidates) {
        if ($taskCandidate -and (Test-Path -LiteralPath $taskCandidate -PathType Leaf)) { return (Resolve-Path -LiteralPath $taskCandidate).Path }
    }
    throw "$Description is missing. See README.md for test dependencies."
}
function Get-SettlementDependencies([switch]$Ui) {
    $taskMaven = Join-Path $env:USERPROFILE '.m2\repository'
    $taskJdbc = Find-SettlementFile @($env:SETTLEMENT_JDBC_JAR,
        (Join-Path $taskMaven 'com\mysql\mysql-connector-j\26.10.0\mysql-connector-j-26.10.0.jar'),
        (Join-Path $taskPeerRuntime 'lib\mysql-connector-j-26.10.0.jar')) 'MySQL JDBC driver'
    $taskMySqlCandidate = if ($env:SETTLEMENT_MYSQL_HOME) { Join-Path $env:SETTLEMENT_MYSQL_HOME 'bin\mysqld.exe' } else { $null }
    $taskMySql = Find-SettlementFile @($taskMySqlCandidate,
        (Join-Path $taskPeerRuntime 'runtime\mysql-8.4.13.1-winx64\bin\mysqld.exe')) 'MySQL 8.4 runtime'
    $taskModules = @()
    if ($Ui) {
        foreach ($taskModule in @('base','graphics','controls')) {
            $taskExplicit = if ($env:SETTLEMENT_JAVAFX_LIB) { Join-Path $env:SETTLEMENT_JAVAFX_LIB "javafx-$taskModule-21.0.10-win.jar" } else { $null }
            $taskModules += Find-SettlementFile @($taskExplicit,
                (Join-Path $taskMaven "org\openjfx\javafx-$taskModule\21.0.10\javafx-$taskModule-21.0.10-win.jar"),
                (Join-Path $taskPeerRuntime "lib\javafx-$taskModule-21.0.10-win.jar")) "JavaFX $taskModule"
        }
    }
    return [pscustomobject]@{ Jdbc=$taskJdbc; MySql=$taskMySql; MySqlHome=(Split-Path (Split-Path $taskMySql -Parent) -Parent); Modules=($taskModules -join ';') }
}
function Assert-SettlementServer([string]$Runtime, [int]$Port) {
    $taskPidFile = Join-Path $Runtime 'server.pid'
    if (-not (Test-Path -LiteralPath $taskPidFile)) { throw 'Owned server PID file is missing.' }
    $taskServerId = [int](Get-Content -LiteralPath $taskPidFile)
    $taskInfo = Get-CimInstance Win32_Process -Filter "ProcessId = $taskServerId"
    $taskData = Join-Path $Runtime 'data'
    if (-not $taskInfo -or -not $taskInfo.CommandLine -or $taskInfo.CommandLine.IndexOf($taskData, [StringComparison]::OrdinalIgnoreCase) -lt 0) { throw 'Database ownership check failed.' }
    $taskListener = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
    if (-not $taskListener -or @($taskListener | Where-Object OwningProcess -eq $taskServerId).Count -eq 0) { throw 'Database port belongs to another process.' }
    return $taskServerId
}
function Start-SettlementServer($Dependencies, [string]$Name, [int]$Port) {
    if ($Name -notin @('settlement-it','integration-it','mysql-billing-it')) { throw 'Invalid isolated runtime name.' }
    $taskRuntime = Join-Path $taskSettlementTarget $Name
    $taskData = Join-Path $taskRuntime 'data'
    New-Item -ItemType Directory -Path $taskRuntime -Force | Out-Null
    if (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) {
        Assert-SettlementServer $taskRuntime $Port | Out-Null
        return $taskRuntime
    }
    if (-not (Test-Path -LiteralPath (Join-Path $taskData 'mysql'))) {
        if ((Test-Path -LiteralPath $taskData) -and (Get-ChildItem -LiteralPath $taskData -Force | Select-Object -First 1)) { throw 'Incomplete database directory preserved for inspection.' }
        & $Dependencies.MySql --no-defaults --initialize-insecure "--basedir=$($Dependencies.MySqlHome)" "--datadir=$taskData" "--log-error=$taskRuntime\initialize.log"
        if ($LASTEXITCODE -ne 0) { throw 'Isolated database initialization failed.' }
    }
    $taskArguments = @('--no-defaults',"--basedir=$($Dependencies.MySqlHome)","--datadir=$taskData",("--port="+$Port),
        '--bind-address=127.0.0.1','--mysqlx=OFF','--skip-log-bin','--default-time-zone=+00:00','--innodb-buffer-pool-size=64M',
        "--log-error=$taskRuntime\server.log","--pid-file=$taskRuntime\server.pid")
    Start-Process -FilePath $Dependencies.MySql -ArgumentList $taskArguments -WindowStyle Hidden | Out-Null
    for ($taskAttempt=0; $taskAttempt -lt 30; $taskAttempt++) {
        Start-Sleep -Milliseconds 300
        if ((Test-Path -LiteralPath (Join-Path $taskRuntime 'server.pid')) -and (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)) {
            Assert-SettlementServer $taskRuntime $Port | Out-Null
            return $taskRuntime
        }
    }
    throw 'Isolated database did not start; check target runtime logs.'
}
function Stop-SettlementServer($Dependencies, [string]$Runtime, [int]$Port) {
    if (-not (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)) { return }
    $taskServerId = Assert-SettlementServer $Runtime $Port
    $taskProcess = Get-Process -Id $taskServerId
    & (Join-Path $Dependencies.MySqlHome 'bin\mysqladmin.exe') --no-defaults --protocol=TCP -h 127.0.0.1 -P $Port -u root shutdown
    if ($LASTEXITCODE -ne 0) { throw 'Isolated database shutdown failed.' }
    if (-not $taskProcess.WaitForExit(10000)) { throw 'Database shutdown is still completing.' }
}
