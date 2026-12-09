. (Join-Path $PSScriptRoot 'Settlement-Runtime.ps1')
Push-Location $taskSettlementRoot
try {
    $taskDependencies = Get-SettlementDependencies -Ui
    $taskRuntime = Join-Path $taskSettlementRoot 'target\settlement-demo'
    $taskGuiFile = Join-Path $taskRuntime 'integration-application.pid'
    $taskRunning = @(Get-CimInstance Win32_Process -Filter "Name = 'javaw.exe'" | Where-Object {
        $_.CommandLine -and $_.CommandLine.Contains($taskSettlementRoot) -and $_.CommandLine.Contains('org.example.integration.LocalIntegrationMain')
    })
    if ($taskRunning.Count -gt 0) {
        $taskRunning[0].ProcessId | Set-Content -LiteralPath $taskGuiFile
        Write-Output 'Airport payment integration (local copy) is already running.'; exit 0
    }
    if (Test-Path -LiteralPath $taskGuiFile) {
        $taskInfo = Get-CimInstance Win32_Process -Filter ('ProcessId = ' + [int](Get-Content -LiteralPath $taskGuiFile))
        if ($taskInfo -and $taskInfo.CommandLine -and $taskInfo.CommandLine.Contains($taskSettlementRoot) -and $taskInfo.CommandLine.Contains('org.example.integration.LocalIntegrationMain')) {
            Write-Output 'Airport payment integration (local copy) is already running.'; exit 0
        }
    }
    $taskRuntime = Start-SettlementServer $taskDependencies 'settlement-demo' 33314
    $taskClasses = Join-Path $taskSettlementRoot 'target\settlement-ui-classes'
    New-Item -ItemType Directory -Path $taskClasses -Force | Out-Null
    $taskSources = @(Get-ChildItem src\main\java -Recurse -Filter '*.java' | ForEach-Object FullName)
    & javac -encoding UTF-8 --release 21 --module-path $taskDependencies.Modules --add-modules javafx.controls -d $taskClasses $taskSources
    if ($LASTEXITCODE -ne 0) { throw 'Compilation failed.' }
    $taskVariables = @('SETTLEMENT_URL','SETTLEMENT_USER','SETTLEMENT_PASSWORD','SETTLEMENT_DATABASE','SETTLEMENT_AIRPORT','SETTLEMENT_DEMO_DATADIR')
    $taskPrevious = @{}; foreach ($taskName in $taskVariables) { $taskPrevious[$taskName] = [Environment]::GetEnvironmentVariable($taskName, 'Process') }
    try {
        $env:SETTLEMENT_URL='jdbc:mysql://127.0.0.1:33314/?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false'
        $env:SETTLEMENT_USER='root'; $env:SETTLEMENT_PASSWORD=''; $env:SETTLEMENT_DATABASE='settlement_demo'; $env:SETTLEMENT_AIRPORT='DEMO'
        $env:SETTLEMENT_DEMO_DATADIR=Join-Path $taskRuntime 'data'
        $taskClassPath=$taskClasses+';'+(Join-Path $taskSettlementRoot 'src\main\resources')+';'+$taskDependencies.Jdbc
        $taskTag=Get-Date -Format 'yyyyMMdd-HHmmss'
        $taskArguments=@('--module-path',('"'+$taskDependencies.Modules+'"'),'--add-modules','javafx.controls','--enable-native-access=javafx.graphics',
            '-cp',('"'+$taskClassPath+'"'),'org.example.integration.LocalIntegrationMain','--local')
        # Oracle's javapath shim can spawn another process; launch the actual JDK binary so the PID is owned.
        $taskProbeOptions=New-Object System.Diagnostics.ProcessStartInfo
        $taskProbeOptions.FileName=(Get-Command java).Source; $taskProbeOptions.Arguments='-XshowSettings:properties -version'
        $taskProbeOptions.UseShellExecute=$false; $taskProbeOptions.CreateNoWindow=$true
        $taskProbeOptions.RedirectStandardError=$true; $taskProbeOptions.RedirectStandardOutput=$true
        $taskProbe=New-Object System.Diagnostics.Process; $taskProbe.StartInfo=$taskProbeOptions
        [void]$taskProbe.Start(); $taskJavaSettings=$taskProbe.StandardError.ReadToEnd(); $taskProbe.WaitForExit()
        $taskJavaHomeMatch=[regex]::Match($taskJavaSettings,'(?m)^\s*java\.home = (.+)\r?$')
        if ($taskProbe.ExitCode -ne 0 -or -not $taskJavaHomeMatch.Success) { throw 'Could not resolve the actual Java runtime.' }
        $taskJavaWindow=Find-SettlementFile @((Join-Path $taskJavaHomeMatch.Groups[1].Value.Trim() 'bin\javaw.exe')) 'Java window runtime'
        $taskProbe.Dispose()
        $taskStartOptions=@{ FilePath=$taskJavaWindow; ArgumentList=$taskArguments; WindowStyle='Normal'; WorkingDirectory=$taskSettlementRoot;
            RedirectStandardOutput="$taskRuntime\integration-$taskTag.log"; RedirectStandardError="$taskRuntime\integration-$taskTag-error.log"; PassThru=$true }
        $taskApp=Start-Process @taskStartOptions
        $taskApp.Id | Set-Content -LiteralPath $taskGuiFile
        Start-Sleep -Milliseconds 1500
        if ($taskApp.HasExited) { Get-Content "$taskRuntime\integration-$taskTag-error.log"; throw 'Experiment UI exited during startup.' }
        Write-Output 'Airport payment integration (local copy) started. Demo database: loopback port 33314.'
    } finally { foreach ($taskName in $taskVariables) { [Environment]::SetEnvironmentVariable($taskName,$taskPrevious[$taskName],'Process') } }
} finally { Pop-Location }
