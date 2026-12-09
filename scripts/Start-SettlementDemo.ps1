. (Join-Path $PSScriptRoot 'Settlement-Runtime.ps1')
Push-Location $taskSettlementRoot
try {
    $taskDependencies = Get-SettlementDependencies -Ui
    $taskRuntime = Join-Path $taskSettlementRoot 'target\settlement-demo'
    $taskGuiFile = Join-Path $taskRuntime 'application.pid'
    if (Test-Path -LiteralPath $taskGuiFile) {
        $taskInfo = Get-CimInstance Win32_Process -Filter ('ProcessId = ' + [int](Get-Content -LiteralPath $taskGuiFile))
        if ($taskInfo -and $taskInfo.CommandLine -and $taskInfo.CommandLine.Contains($taskSettlementRoot) -and $taskInfo.CommandLine.Contains('org.example.settlement.ui.SettlementApp')) {
            Write-Output 'Payment & Exit local experiment is already running.'; exit 0
        }
    }
    $taskRuntime = Start-SettlementServer $taskDependencies 'settlement-demo' 33312
    $taskClasses = Join-Path $taskSettlementRoot 'target\settlement-ui-classes'
    New-Item -ItemType Directory -Path $taskClasses -Force | Out-Null
    $taskSources = @(Get-ChildItem src\main\java -Recurse -Filter '*.java' | ForEach-Object FullName)
    & javac -encoding UTF-8 --release 21 --module-path $taskDependencies.Modules --add-modules javafx.controls -d $taskClasses $taskSources
    if ($LASTEXITCODE -ne 0) { throw 'Compilation failed.' }
    $taskVariables = @('SETTLEMENT_URL','SETTLEMENT_USER','SETTLEMENT_PASSWORD','SETTLEMENT_DATABASE','SETTLEMENT_AIRPORT','SETTLEMENT_DEMO_DATADIR')
    $taskPrevious = @{}; foreach ($taskName in $taskVariables) { $taskPrevious[$taskName] = [Environment]::GetEnvironmentVariable($taskName, 'Process') }
    try {
        $env:SETTLEMENT_URL='jdbc:mysql://127.0.0.1:33312/?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false'
        $env:SETTLEMENT_USER='root'; $env:SETTLEMENT_PASSWORD=''; $env:SETTLEMENT_DATABASE='settlement_demo'; $env:SETTLEMENT_AIRPORT='DEMO'
        $env:SETTLEMENT_DEMO_DATADIR=Join-Path $taskRuntime 'data'
        $taskClassPath=$taskClasses+';'+(Join-Path $taskSettlementRoot 'src\main\resources')+';'+$taskDependencies.Jdbc
        $taskTag=Get-Date -Format 'yyyyMMdd-HHmmss'
        $taskArguments=@('--module-path',('"'+$taskDependencies.Modules+'"'),'--add-modules','javafx.controls','--enable-native-access=javafx.graphics',
            '-cp',('"'+$taskClassPath+'"'),'org.example.settlement.ui.SettlementApp','--setup-demo')
        $taskStartOptions=@{ FilePath=(Get-Command javaw).Source; ArgumentList=$taskArguments; WindowStyle='Hidden'; WorkingDirectory=$taskSettlementRoot;
            RedirectStandardOutput="$taskRuntime\application-$taskTag.log"; RedirectStandardError="$taskRuntime\application-$taskTag-error.log"; PassThru=$true }
        $taskApp=Start-Process @taskStartOptions
        $taskApp.Id | Set-Content -LiteralPath $taskGuiFile
        Start-Sleep -Milliseconds 1500
        if ($taskApp.HasExited) { Get-Content "$taskRuntime\application-$taskTag-error.log"; throw 'Experiment UI exited during startup.' }
        Write-Output 'Payment & Exit local experiment started. Demo database: loopback port 33312.'
    } finally { foreach ($taskName in $taskVariables) { [Environment]::SetEnvironmentVariable($taskName,$taskPrevious[$taskName],'Process') } }
} finally { Pop-Location }
