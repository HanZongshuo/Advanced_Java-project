param([switch]$PrepareOnly)
. (Join-Path $PSScriptRoot 'Local-Runtime.ps1')
Push-Location $taskProjectRoot
try {
    New-Item -ItemType Directory -Path "$taskLocalRoot\logs","$taskLocalRoot\resources","$taskLocalRoot\classes","$taskLocalRoot\mysql" -Force | Out-Null
    $taskGuiPidFile = Join-Path $taskLocalRoot 'gui.pid'
    if (-not $PrepareOnly -and (Test-LocalGuiRunning)) { Write-Output 'Parking interface is already running.'; exit 0 }
    if (-not (Test-Path -LiteralPath $taskSettingsFile)) {
        $taskMySql = Join-Path $taskLocalRoot 'runtime\mysql-8.4.13.1-winx64'
        if (-not (Test-Path -LiteralPath "$taskMySql\bin\mysqld.exe")) { throw 'Project-local MySQL 8.4 runtime is missing.' }
        $taskPort = 33308
        while (Get-NetTCPConnection -LocalPort $taskPort -State Listen -ErrorAction SilentlyContinue) { $taskPort++; if ($taskPort -gt 33318) { throw 'No free local project database port.' } }
        $taskSettings = [pscustomobject]@{ Port=$taskPort; MySqlHome=$taskMySql; AdminPassword=(New-LocalProtectedPassword); AppPassword=(New-LocalProtectedPassword); Seeded=$false }
        $taskSettings | ConvertTo-Json | Set-Content -LiteralPath $taskSettingsFile -Encoding UTF8
    }
    $taskSettings = Read-LocalSettings
    $taskModulePath = (@(Get-ChildItem "$taskLocalRoot\lib\javafx-*-win.jar" | ForEach-Object FullName) -join ';')
    $taskJdbc = Join-Path $taskLocalRoot 'lib\mysql-connector-j-26.10.0.jar'
    if (-not $taskModulePath -or -not (Test-Path -LiteralPath $taskJdbc)) { throw 'Local JavaFX/JDBC libraries are missing.' }
    $taskSources = @(Get-ChildItem src\main\java -Recurse -Filter '*.java' | ForEach-Object FullName)
    $taskSources += (Join-Path $taskProjectRoot 'tools\LocalDatabaseSetup.java')
    & javac -encoding UTF-8 --release 21 --module-path $taskModulePath --add-modules javafx.controls -cp $taskJdbc -d "$taskLocalRoot\classes" @taskSources
    if ($LASTEXITCODE -ne 0) { throw 'Full project compilation failed.' }

    $taskData = Join-Path $taskLocalRoot 'mysql\data'
    if (-not (Test-Path -LiteralPath (Join-Path $taskData 'mysql'))) {
        if ((Test-Path -LiteralPath $taskData) -and (Get-ChildItem -LiteralPath $taskData -Force | Select-Object -First 1)) { throw 'Incomplete database initialization. Existing files have been preserved.' }
        & "$($taskSettings.MySqlHome)\bin\mysqld.exe" --no-defaults --initialize-insecure "--basedir=$($taskSettings.MySqlHome)" "--datadir=$taskData" "--log-error=$taskLocalRoot\logs\mysql-initialize.log"
        if ($LASTEXITCODE -ne 0) { throw 'Local database initialization failed. See .local/logs/mysql-initialize.log.' }
    }
    $taskListening = Get-NetTCPConnection -LocalPort $taskSettings.Port -State Listen -ErrorAction SilentlyContinue
    if ($taskListening) { Assert-LocalServerOwner $taskSettings | Out-Null }
    else {
        $taskArgs = @('--no-defaults',"--basedir=$($taskSettings.MySqlHome)","--datadir=$taskData",("--port=" + $taskSettings.Port),'--bind-address=127.0.0.1','--mysqlx=OFF','--skip-log-bin','--default-time-zone=+00:00','--innodb-buffer-pool-size=128M',"--log-error=$taskLocalRoot\logs\mysql-server.log","--pid-file=$taskLocalRoot\mysql\server.pid")
        $taskServer = Start-Process -FilePath "$($taskSettings.MySqlHome)\bin\mysqld.exe" -ArgumentList $taskArgs -WindowStyle Hidden -PassThru
        $taskServer.Id | Set-Content -LiteralPath "$taskLocalRoot\mysql\launcher.pid"
        $taskReady = $false
        for ($taskAttempt=0; $taskAttempt -lt 30; $taskAttempt++) {
            Start-Sleep -Milliseconds 300
            if ((Test-Path -LiteralPath "$taskLocalRoot\mysql\server.pid") -and (Get-NetTCPConnection -LocalPort $taskSettings.Port -State Listen -ErrorAction SilentlyContinue)) { $taskReady=$true; break }
        }
        if (-not $taskReady) { throw 'Local database did not start. See .local/logs/mysql-server.log.' }
        Assert-LocalServerOwner $taskSettings | Out-Null
    }
    if (-not $taskSettings.Seeded) {
        Invoke-LocalDatabaseHelper 'initialize' $taskSettings
        $taskSettings.Seeded = $true
        $taskSettings | ConvertTo-Json | Set-Content -LiteralPath $taskSettingsFile -Encoding UTF8
    }
    @("activeAirport=HIA","HIA.xml=harbor-airport.xml",("HIA.jdbcUrl=jdbc:mysql://127.0.0.1:" + $taskSettings.Port + '/harbor_parking?serverTimezone=UTC&connectTimeout=5000')) | Set-Content -LiteralPath "$taskLocalRoot\resources\airports.properties" -Encoding ASCII
    if ($PrepareOnly) { Write-Output ('Local runtime ready on port ' + $taskSettings.Port); exit 0 }
    $taskClassPath = "$taskLocalRoot\resources;$taskLocalRoot\classes;$taskProjectRoot\src\main\resources;$taskJdbc"
    $taskTag = Get-Date -Format 'yyyyMMdd-HHmmss'
    $taskOutput = Join-Path $taskLocalRoot "logs\application-$taskTag.log"
    $taskError = Join-Path $taskLocalRoot "logs\application-$taskTag-error.log"
    $taskJavaArgs = @('--module-path',('"'+$taskModulePath+'"'),'--add-modules','javafx.controls','--enable-native-access=javafx.graphics','-cp',('"'+$taskClassPath+'"'),'org.example.Main')
    $taskOldUser = $env:MIA_DB_USER; $taskOldPassword = $env:MIA_DB_PASSWORD
    try {
        $env:MIA_DB_USER = 'mia_local'; $env:MIA_DB_PASSWORD = Get-LocalPassword $taskSettings.AppPassword
        $taskApp = Start-Process -FilePath (Get-Command javaw).Source -ArgumentList $taskJavaArgs -WorkingDirectory $taskProjectRoot -WindowStyle Hidden -RedirectStandardOutput $taskOutput -RedirectStandardError $taskError -PassThru
    } finally { $env:MIA_DB_USER = $taskOldUser; $env:MIA_DB_PASSWORD = $taskOldPassword }
    $taskApp.Id | Set-Content -LiteralPath $taskGuiPidFile
    [pscustomobject]@{ Output=$taskOutput; Error=$taskError } | ConvertTo-Json | Set-Content -LiteralPath "$taskLocalRoot\latest-logs.json" -Encoding UTF8
    Start-Sleep -Milliseconds 1200
    $taskApp.Refresh()
    if ($taskApp.HasExited) { Get-Content -LiteralPath $taskError; throw 'Parking interface exited. See .local/logs.' }
    Write-Output ('Parking interface started; local MySQL port ' + $taskSettings.Port + '.')
} finally { Pop-Location }
