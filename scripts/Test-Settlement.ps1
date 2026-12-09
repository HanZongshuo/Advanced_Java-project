. (Join-Path $PSScriptRoot 'Settlement-Runtime.ps1')
Push-Location $taskSettlementRoot
try {
    $taskDependencies=Get-SettlementDependencies
    $taskRuntime=Start-SettlementServer $taskDependencies 'settlement-it' 33311
    $taskClasses=Join-Path $taskSettlementRoot 'target\settlement-test-classes'
    New-Item -ItemType Directory -Path $taskClasses -Force | Out-Null
    try {
        & javac -encoding UTF-8 --release 21 -sourcepath 'src\main\java;src\test\java' -d $taskClasses src\test\java\org\example\settlement\SettlementIntegrationTest.java src\test\java\org\example\settlement\SettlementRecordsTest.java
        if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
        $taskOldUrl=$env:SETTLEMENT_TEST_URL; $taskOldData=$env:SETTLEMENT_TEST_DATADIR
        try {
            $env:SETTLEMENT_TEST_URL='jdbc:mysql://127.0.0.1:33311/?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false'
            $env:SETTLEMENT_TEST_DATADIR=Join-Path $taskRuntime 'data'
            & java -cp ($taskClasses+';src\main\resources;'+$taskDependencies.Jdbc) org.example.settlement.SettlementIntegrationTest 2>&1 | Tee-Object -FilePath (Join-Path $taskRuntime 'results.log')
            if ($LASTEXITCODE -ne 0) { throw 'Settlement integration verification failed.' }
            & java -cp ($taskClasses+';src\main\resources;'+$taskDependencies.Jdbc) org.example.settlement.SettlementRecordsTest 2>&1 | Tee-Object -FilePath (Join-Path $taskRuntime 'records-results.log')
            if ($LASTEXITCODE -ne 0) { throw 'Settlement records verification failed.' }
        } finally { $env:SETTLEMENT_TEST_URL=$taskOldUrl; $env:SETTLEMENT_TEST_DATADIR=$taskOldData }
    } finally { Stop-SettlementServer $taskDependencies $taskRuntime 33311 }
} finally { Pop-Location }
