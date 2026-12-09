. (Join-Path $PSScriptRoot 'Settlement-Runtime.ps1')
$taskRuntime=Join-Path $taskSettlementRoot 'target\settlement-demo'
$taskGuiFile=Join-Path $taskRuntime 'application.pid'
if (Test-Path -LiteralPath $taskGuiFile) {
    $taskInfo=Get-CimInstance Win32_Process -Filter ('ProcessId = '+[int](Get-Content -LiteralPath $taskGuiFile))
    if ($taskInfo -and $taskInfo.CommandLine -and $taskInfo.CommandLine.Contains($taskSettlementRoot) -and $taskInfo.CommandLine.Contains('org.example.settlement.ui.SettlementApp')) { throw 'Close the experiment window before stopping its database.' }
}
Stop-SettlementServer (Get-SettlementDependencies) $taskRuntime 33312
Write-Output 'Experiment database stopped; demo data retained.'
