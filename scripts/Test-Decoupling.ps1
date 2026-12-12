param([switch]$Integration, [string]$TargetRoot)

$taskPreviousTestTarget = $env:PARKING_TEST_TARGET
if ($TargetRoot) { $env:PARKING_TEST_TARGET = $TargetRoot }

. (Join-Path $PSScriptRoot 'Settlement-Runtime.ps1')
Push-Location $taskSettlementRoot
try {
    $taskDependencies = Get-SettlementDependencies -Ui
    $taskClasses = Join-Path $taskSettlementTarget 'decoupling-test-classes'
    New-Item -ItemType Directory -Path $taskClasses -Force | Out-Null
    $taskSources = @(Get-ChildItem -LiteralPath 'src\main\java','src\test\java' -Recurse -Filter '*.java' | ForEach-Object FullName)
    & javac '-J-Duser.language=en' -encoding UTF-8 --release 21 --module-path $taskDependencies.Modules --add-modules javafx.controls -d $taskClasses $taskSources
    if ($LASTEXITCODE -ne 0) { throw 'Compilation failed.' }
    $taskClasspath = $taskClasses + ';src\main\resources;' + $taskDependencies.Jdbc

    function Invoke-DecouplingTest([string]$Class) {
        $taskSavedPreference = $ErrorActionPreference
        try {
            # Windows PowerShell otherwise treats native stderr as a terminating error before the full Java stack is logged.
            $ErrorActionPreference = 'Continue'
            & java '-Duser.language=en' -cp $taskClasspath $Class 2>&1 | Tee-Object -FilePath (Join-Path $taskClasses (($Class -split '\.')[-1] + '.log'))
            $taskTestExit = $LASTEXITCODE
        } finally { $ErrorActionPreference = $taskSavedPreference }
        if ($taskTestExit -ne 0) { throw "$Class failed; see $taskClasses logs." }
    }

    foreach ($taskTest in @('org.example.billing.FeeCalculatorTest','org.example.statistics.StatisticsCalculatorTest',
            'org.example.simulation.VehicleClassificationTest','org.example.time.TimeControllerTest','org.example.bootstrap.RuntimeConfigurationTest',
            'org.example.application.ParkingPortTest','org.example.architecture.ArchitectureBoundaryTest')) {
        Invoke-DecouplingTest $taskTest
    }
    if ($Integration) {
        $taskVariables = @('SETTLEMENT_TEST_URL','SETTLEMENT_TEST_DATADIR','MIA_BILLING_TEST_URL','MIA_BILLING_TEST_DATADIR','MIA_BILLING_TEST_USER','MIA_BILLING_TEST_PASSWORD')
        $taskSaved = @{}
        foreach ($taskName in $taskVariables) { $taskSaved[$taskName] = [Environment]::GetEnvironmentVariable($taskName, 'Process') }
        try {
            $taskSuites = @(
                @{ Name='integration-it'; Port=33318; Tests=@('org.example.integration.MiaAirportIntegrationTest',
                    'org.example.simulation.MaintenanceIntegrationTest','org.example.simulation.SecurityOperationsIntegrationTest',
                    'org.example.simulation.AccessibilityIntegrationTest','org.example.settlement.AutomaticSettlementIntegrationTest',
                    'org.example.statistics.StatisticsIntegrationTest','org.example.application.CoreParkingIntegrationTest') },
                @{ Name='settlement-it'; Port=33319; Tests=@('org.example.settlement.SettlementIntegrationTest','org.example.settlement.SettlementRecordsTest') },
                @{ Name='mysql-billing-it'; Port=33320; Tests=@('org.example.simulation.BillingIntegrationTest') }
            )
            foreach ($taskSuite in $taskSuites) {
                $taskRuntime = Start-SettlementServer $taskDependencies $taskSuite.Name $taskSuite.Port
                try {
                    $taskUrl = 'jdbc:mysql://127.0.0.1:' + $taskSuite.Port + '/?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false'
                    $env:SETTLEMENT_TEST_URL = $taskUrl
                    $env:SETTLEMENT_TEST_DATADIR = Join-Path $taskRuntime 'data'
                    $env:MIA_BILLING_TEST_URL = $taskUrl
                    $env:MIA_BILLING_TEST_DATADIR = Join-Path $taskRuntime 'data'
                    $env:MIA_BILLING_TEST_USER = 'root'
                    $env:MIA_BILLING_TEST_PASSWORD = ''
                    foreach ($taskTest in $taskSuite.Tests) { Invoke-DecouplingTest $taskTest }
                } finally { Stop-SettlementServer $taskDependencies $taskRuntime $taskSuite.Port }
            }
        } finally {
            foreach ($taskName in $taskVariables) { [Environment]::SetEnvironmentVariable($taskName, $taskSaved[$taskName], 'Process') }
        }
    }
} finally { Pop-Location; $env:PARKING_TEST_TARGET = $taskPreviousTestTarget }
