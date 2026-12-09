. (Join-Path $PSScriptRoot 'Settlement-Runtime.ps1')
Push-Location $taskSettlementRoot
try {
    $taskDependencies=Get-SettlementDependencies -Ui
    $taskRuntime=Start-SettlementServer $taskDependencies 'integration-it' 33315
    $taskClasses=Join-Path $taskSettlementRoot 'target\statistics-test-classes'
    New-Item -ItemType Directory -Path $taskClasses -Force | Out-Null
    try {
        $taskSources=@(Get-ChildItem src\main\java -Recurse -Filter '*.java' | ForEach-Object FullName)
        & javac -encoding UTF-8 --release 21 --module-path $taskDependencies.Modules --add-modules javafx.controls -d $taskClasses $taskSources src\test\java\org\example\statistics\StatisticsCalculatorTest.java src\test\java\org\example\statistics\StatisticsIntegrationTest.java
        if ($LASTEXITCODE -ne 0) { throw 'Statistics compilation failed.' }
        & java -cp $taskClasses org.example.statistics.StatisticsCalculatorTest 2>&1 | Tee-Object -FilePath (Join-Path $taskRuntime 'statistics-calculator-results.log')
        if ($LASTEXITCODE -ne 0) { throw 'Statistics calculation verification failed.' }
        $taskOldUrl=$env:SETTLEMENT_TEST_URL; $taskOldData=$env:SETTLEMENT_TEST_DATADIR
        try {
            $env:SETTLEMENT_TEST_URL='jdbc:mysql://127.0.0.1:33315/?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false'
            $env:SETTLEMENT_TEST_DATADIR=Join-Path $taskRuntime 'data'
            & java --module-path $taskDependencies.Modules --add-modules javafx.controls -cp ($taskClasses+';src\main\resources;'+$taskDependencies.Jdbc) org.example.statistics.StatisticsIntegrationTest 2>&1 | Tee-Object -FilePath (Join-Path $taskRuntime 'statistics-mysql-results.log')
            if ($LASTEXITCODE -ne 0) { throw 'Statistics MySQL verification failed.' }
        } finally { $env:SETTLEMENT_TEST_URL=$taskOldUrl; $env:SETTLEMENT_TEST_DATADIR=$taskOldData }
    } finally { Stop-SettlementServer $taskDependencies $taskRuntime 33315 }
} finally { Pop-Location }
